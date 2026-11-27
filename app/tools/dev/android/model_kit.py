#!/usr/bin/env python3
# Usage (called by drop-in-model.sh; stdlib only, run with python3 -I):
#   model_kit.py inspect  <kit-dir> --law-pack <name> --plan <out.json> [--allow-fake] [--l1-arm A] [--l2-arm A] [--l1-only]
#   model_kit.py view     <plan.json> <view-dir>         flat folder of symlinks for the kit golden tests (CF_S05_KIT)
#   model_kit.py assemble <plan.json> <stage-assets-dir> --tok-l1 <tokenizer.bin> --tok-l2 <tokenizer.bin>
#   model_kit.py verify   <bundle-dir>                   every file listed in model-bundle.json, same bytes and sha256, nothing else
#   model_kit.py fingerprint <bundle-dir>                prints the bundle's source fingerprint ("" when none)
#
# A STUDENT-05 phone kit = what s05_export_onnx.py writes, per layer: student-manifest-2.<l1|l2>-<arm>.json (FINAL:
# thresholds and, layer 1, the FWD-1 tau filled by --finalize (optional in a --l1-only kit); the .draft.json is refused), the int8 model app.model names
# (+ its .data when external), the tokenizer.json copy app.tokenizer names, and the golden vectors
# decoder-golden-student05-<layer>-<arm>.jsonl / text-golden-student05-<layer>-<arm>.jsonl. Layers may sit in one folder or in
# one sub-folder each (export/<run>/). Never opens a file or folder whose name matches /exam[-_ ]?2/i.
#
# The bundle the APK carries (platform/models/ModelBundle.kt, schema model-bundle-1) is assets/models/student-05/:
#   model-bundle.json, l1/<final manifest, phone copy>, l1/<model>.onnx, l1/tokenizer.bin (CFTK),
#   l2/<final manifest, phone copy>, l2/<model>.onnx [+ .onnx.data], l2/tokenizer.bin (CFQ3)
# The phone copy of a manifest differs from the kit's in two places only: app.tokenizer names the compact tokenizer.bin (its
# sha256; source_sha256 stays the tokenizer.json it was built from, which the runtime checks against the file's header) and
# files keeps only the shipped key. Counts, names and hashes only: nothing here reads post text.
import hashlib, json, math, os, re, shutil, sys, time

EXAM2 = re.compile(r'exam[-_ ]?2', re.I)
SAFE_NAME = re.compile(r'[A-Za-z0-9][A-Za-z0-9._-]{0,127}$')
SEGMENT = re.compile(r'[A-Za-z0-9][A-Za-z0-9._-]{0,191}$')
SHA = re.compile(r'[0-9a-f]{64}$')
BUNDLE = 'student-05'
TOOL = 'drop-in-model 1'
OUTPUTS_REQUIRED = ['logits_F1', 'logits_F5', 'ptr_logits', 'count_logits']
F10_OUTPUT = 'f10_ptr_logits'                         # optional, student-manifest-2 minor 1 (f10_pointer block)


class KitError(Exception):
    pass


def die(msg):
    print('REFUSED: ' + msg, file=sys.stderr)
    sys.exit(3)


def no_exam2(path):
    if EXAM2.search(path):
        raise KitError('path matches the sealed exam-2 pattern, not opened: ' + os.path.basename(path))


def listdir(d):
    no_exam2(d)
    return sorted(n for n in os.listdir(d) if not EXAM2.search(n))


def sha256(p):
    no_exam2(p)
    h = hashlib.sha256()
    with open(p, 'rb') as f:
        for c in iter(lambda: f.read(1 << 20), b''):
            h.update(c)
    return h.hexdigest()


def read_json(p):
    no_exam2(p)
    with open(p, encoding='utf-8') as f:
        return json.load(f)


def count_lines(p):
    no_exam2(p)
    with open(p, 'rb') as f:
        return sum(1 for line in f if line.strip())


# ------------------------------------------------------------------------------------------------------------- inspect
MAN_RE = re.compile(r'student-manifest-2\.(l[12])-([A-Za-z0-9._-]+?)(\.draft)?\.json$')


def candidates(kit):
    """(layer, arm, draft?, path) of every manifest in the kit folder and its direct sub-folders."""
    out = []
    dirs = [kit] + [os.path.join(kit, n) for n in listdir(kit) if os.path.isdir(os.path.join(kit, n))]
    for d in dirs:
        for n in listdir(d):
            m = MAN_RE.match(n)
            if m and os.path.isfile(os.path.join(d, n)):
                out.append((m.group(1), m.group(2), bool(m.group(3)), os.path.join(d, n)))
    return out


def thresholds_ok(t):
    if not isinstance(t, dict):
        return False
    for lang in ('zh', 'en'):
        v = t.get(lang)
        if not isinstance(v, dict):
            return False
        for k in ('t4', 't5'):
            x = v.get(k)
            if x == 'argmax':
                continue
            if not isinstance(x, (int, float)) or isinstance(x, bool) or not (0 <= x <= 1):
                return False
    return True


def check_layer(layer, arm, path, law_pack, allow_fake, problems, forward_required=True):
    d = os.path.dirname(path)
    m = read_json(path)
    p = lambda s: problems.append(f'{layer} ({os.path.basename(path)}): {s}')
    if m.get('manifest') != 'student-manifest-2':
        p(f'manifest is {m.get("manifest")!r}, not the FINAL "student-manifest-2" (fill thresholds / tau with s05_export_onnx.py --finalize)')
    if m.get('layer') != int(layer[1]):
        p(f'layer field {m.get("layer")!r}')
    if m.get('law_pack') != law_pack:
        p(f'law_pack {m.get("law_pack")!r}, the app runs {law_pack}')
    student = m.get('student') or ''
    if not SAFE_NAME.match(student):
        p(f'student id {student!r} is not a safe name')
    fake = 'fake' in student.lower()
    if fake and not allow_fake:
        p(f'student {student!r} is a FAKE (random-weight) model: refused (only a rehearsal may pass --allow-fake)')
    if not thresholds_ok(m.get('f6a_thresholds')):
        p('f6a_thresholds missing or malformed (zh / en, t4 / t5 each a number in [0, 1] or "argmax")')
    app = m.get('app')
    if not isinstance(app, dict):
        p('no app block'); return None
    files = m.get('files') or {}
    key = app.get('model')
    spec = files.get(key) if isinstance(files, dict) else None
    if not isinstance(spec, dict):
        p(f'app.model {key!r} not in files'); return None
    mf = spec.get('file') or ''
    if not SEGMENT.match(mf) or not mf.endswith('.onnx'):
        p(f'model file name {mf!r}')
        return None
    model = os.path.join(d, mf)
    data = model + '.data'
    if not os.path.isfile(model):
        p(f'model file {mf} missing'); return None
    ext = bool(spec.get('external_data'))
    if ext != os.path.isfile(data):
        p(f'external_data={ext} but {mf}.data {"missing" if ext else "present"}')
    total = os.path.getsize(model) + (os.path.getsize(data) if ext and os.path.isfile(data) else 0)
    if spec.get('bytes') != total:
        p(f'{mf}: manifest bytes {spec.get("bytes")} != {total} on disk')
    msha = sha256(model)
    if spec.get('sha256') != msha:
        p(f'{mf}: sha256 {msha[:12]}... != manifest {str(spec.get("sha256"))[:12]}...')
    dsha = None
    if ext and os.path.isfile(data):
        dsha = sha256(data)
        if spec.get('data_sha256') != dsha or app.get('data_sha256') != dsha:
            p(f'{mf}.data: sha256 {dsha[:12]}... != manifest (files.data_sha256 / app.data_sha256)')
    elif app.get('data_sha256') not in (None, ''):
        p('app.data_sha256 set without an external-data file')
    tok = app.get('tokenizer') or {}
    tf = tok.get('file') or ''
    tpath = os.path.join(d, tf)
    tsha = None
    if not SEGMENT.match(tf) or not os.path.isfile(tpath):
        p(f'tokenizer file {tf!r} missing')
    else:
        tsha = sha256(tpath)
        if tok.get('sha256') != tsha:
            p(f'tokenizer {tf}: sha256 {tsha[:12]}... != manifest')
        if tok.get('source_sha256') not in (None, tsha):
            p(f'tokenizer {tf}: source_sha256 differs from the file (the compact file is built from this copy)')
        if not tf.endswith('.json'):
            p(f'tokenizer {tf}: expected the tokenizer.json copy (the compact form is built here)')
    enc = m.get('encoding') or {}
    need = ('cls_id', 'sep_id', 'marker_id', 'max_len') if layer == 'l1' else ('im_start', 'eot', 'nl_marker', 'max_len')
    for k in need:
        if not isinstance(enc.get(k), int):
            p(f'encoding.{k} missing')
    if layer == 'l1':
        # FWD-1 sends layer-1 units to layer 2, so a kit with layer 2 needs it. A layer-1-only kit (--l1-only, the lite edition)
        # may leave app.forward out: the app never forwards there (StudentManifest2 reads it as optional).
        # When present it must still be well formed.
        fw = app.get('forward')
        if fw is not None or forward_required:
            fw = fw if isinstance(fw, dict) else {}
            tau = fw.get('tau')
            if fw.get('rule') != 'fwd-1' or not isinstance(tau, (int, float)) or isinstance(tau, bool) or not math.isfinite(tau) or tau < 0:
                p('app.forward must be {rule: fwd-1, tau >= 0} (s05-score.mjs --cascade decision)'
                  + ('' if fw or not forward_required else '; only a layer-1-only kit (--l1-only, lite edition) may leave it out'))
    elif 'forward' in app:
        p('a forward rule belongs to the layer-1 manifest')
    outs = list(((m.get('onnx') or {}).get('outputs') or {}).keys())
    for o in OUTPUTS_REQUIRED:
        if o not in outs:
            p(f'onnx.outputs lacks {o}')
    # student-manifest-2 minor 1: the optional F10 sentence pointer
    f10 = m.get('f10_pointer')
    if f10 is not None:
        minor = m.get('manifest_minor', 0)
        if not isinstance(minor, int) or isinstance(minor, bool) or minor < 1:
            p(f'f10_pointer needs manifest_minor >= 1 (it is {minor!r})')
        if not isinstance(f10, dict) or f10.get('output') != F10_OUTPUT or f10.get('fact') != 'F10' or f10.get('per_slot') is not True or f10.get('none_index') != 0:
            p('f10_pointer must be {fact F10, output f10_ptr_logits, per_slot true, none_index 0}')
        else:
            if F10_OUTPUT not in outs:
                p(f'onnx.outputs lacks {F10_OUTPUT} (the manifest has an f10_pointer block)')
            t = f10.get('threshold')
            if f10.get('decided') is not True:
                p('f10_pointer.threshold not decided (s05_f10.py decision; s05_export_onnx.py --finalize --f10-decision)')
            elif t is not None and not (isinstance(t, (int, float)) and not isinstance(t, bool) and 0 < t < 1):
                p(f'f10_pointer.threshold {t!r}: null (disabled) or a number in (0, 1)')
    goldens = {}
    for kind in ('decoder', 'text'):
        g = os.path.join(d, f'{kind}-golden-student05-{layer}-{arm}.jsonl')
        if os.path.isfile(g):
            goldens[kind] = {'path': g, 'rows': count_lines(g), 'sha256': sha256(g)}
        else:
            p(f'{os.path.basename(g)} missing (the kit golden tests need it)')
    drafts = [os.path.join(d, n) for n in listdir(d) if n == f'student-manifest-2.{layer}-{arm}.draft.json']
    return {
        'layer': layer, 'arm': arm, 'dir': d, 'manifest': path, 'manifest_sha256': sha256(path), 'draft': drafts[0] if drafts else None,
        'student': student, 'fake': fake, 'model': model, 'model_sha256': msha, 'model_bytes': os.path.getsize(model),
        'data': data if ext else None, 'data_sha256': dsha, 'data_bytes': os.path.getsize(data) if ext and os.path.isfile(data) else 0,
        'tokenizer_json': tpath, 'tokenizer_json_sha256': tsha, 'tokenizer_name': m.get('tokenizer'),
        'outputs': outs, 'goldens': goldens, 'thresholds': m.get('f6a_thresholds'),
        'tau': (app.get('forward') or {}).get('tau'), 'peak_bytes_estimate': app.get('peak_bytes_estimate'),
        'f10_threshold': (f10 or {}).get('threshold') if isinstance(f10, dict) else None, 'f10_pointer': isinstance(f10, dict),
    }


def inspect(a):
    kit = os.path.abspath(a.kit)
    no_exam2(kit)
    if not os.path.isdir(kit):
        die(f'{kit} is not a folder')
    cands = candidates(kit)
    problems, layers = [], {}
    wanted = ['l1'] if a.l1_only else ['l1', 'l2']
    for layer in wanted:
        arm_pick = a.l1_arm if layer == 'l1' else a.l2_arm
        finals = [c for c in cands if c[0] == layer and not c[2] and (arm_pick is None or c[1] == arm_pick)]
        drafts = [c for c in cands if c[0] == layer and c[2] and (arm_pick is None or c[1] == arm_pick)]
        if not finals:
            problems.append(f'{layer}: no FINAL student-manifest-2.{layer}-<arm>.json' + (f' (only draft(s): {", ".join(os.path.basename(c[3]) for c in drafts)}: run s05_export_onnx.py --finalize)' if drafts else ''))
            continue
        if len(finals) > 1:
            problems.append(f'{layer}: {len(finals)} final manifests ({", ".join(os.path.relpath(c[3], kit) for c in finals)}): pick one with --{layer}-arm')
            continue
        _, arm, _, path = finals[0]
        r = check_layer(layer, arm, path, a.law_pack, a.allow_fake, problems, forward_required=not a.l1_only)
        if r:
            layers[layer] = r
    if len(layers) == 2:
        if layers['l1']['fake'] != layers['l2']['fake']:
            problems.append('one layer is FAKE and the other is not: refused')
    plan = {'tool': TOOL, 'kit': kit, 'law_pack': a.law_pack, 'allow_fake': a.allow_fake, 'layers': layers,
            'inspected_at': time.strftime('%Y-%m-%dT%H:%M:%S%z')}
    fp = hashlib.sha256(json.dumps([TOOL, a.allow_fake] + [[l['manifest_sha256'], l['model_sha256'], l['data_sha256'], l['tokenizer_json_sha256']] for _, l in sorted(layers.items())]).encode()).hexdigest()
    plan['fingerprint'] = fp
    fake = any(l['fake'] for l in layers.values())
    short = '-'.join(layers[k]['model_sha256'][:8] for k in sorted(layers))
    plan['version'] = ('fake-' if fake else '') + 's05-' + short
    if problems:
        print('kit validation FAILED (%d problem%s):' % (len(problems), '' if len(problems) == 1 else 's'), file=sys.stderr)
        for x in problems:
            print('  - ' + x, file=sys.stderr)
        sys.exit(3)
    with open(a.plan, 'w', encoding='utf-8') as f:
        json.dump(plan, f, indent=1, ensure_ascii=False)
    for k, l in sorted(layers.items()):
        print(f'{k}: {l["student"]}{" (FAKE)" if l["fake"] else ""}  model {os.path.basename(l["model"])} {l["model_bytes"] + l["data_bytes"]:,} B '
              f'sha256 {l["model_sha256"][:12]}  tokenizer {os.path.basename(l["tokenizer_json"])} {l["tokenizer_json_sha256"][:12]}  '
              f'goldens decoder {l["goldens"]["decoder"]["rows"]} / text {l["goldens"]["text"]["rows"]} rows')
    print(f'kit OK  version {plan["version"]}  fingerprint {fp[:16]}')


# ---------------------------------------------------------------------------------------------------------------- view
def view(plan_path, out):
    plan = read_json(plan_path)
    if os.path.isdir(out):
        shutil.rmtree(out)
    os.makedirs(out)
    for l in plan['layers'].values():
        links = [l['manifest']] + ([l['draft']] if l['draft'] else []) + [g['path'] for g in l['goldens'].values()] + [l['tokenizer_json']]
        for src in links:
            os.symlink(src, os.path.join(out, os.path.basename(src)))
    print(f'golden view: {out}')


# ------------------------------------------------------------------------------------------------------------ assemble
def copy_checked(src, dst, want):
    shutil.copyfile(src, dst)
    got = sha256(dst)
    if got != want:
        raise KitError(f'copy of {os.path.basename(src)} has sha256 {got[:12]}..., expected {want[:12]}...')


def assemble(a):
    plan = read_json(a.plan)
    stage = os.path.abspath(a.stage)
    if os.path.isdir(stage):
        shutil.rmtree(stage)
    bdir = os.path.join(stage, 'models', BUNDLE)
    os.makedirs(bdir)
    toks = {'l1': a.tok_l1, 'l2': a.tok_l2}
    index_layers = {}
    for key, l in sorted(plan['layers'].items()):
        ld = os.path.join(bdir, key)
        os.makedirs(ld)
        m = read_json(l['manifest'])
        entries = []
        mf = os.path.basename(l['model'])
        copy_checked(l['model'], os.path.join(ld, mf), l['model_sha256'])
        entries.append((f'{key}/{mf}', os.path.join(ld, mf), 'model'))
        if l['data']:
            copy_checked(l['data'], os.path.join(ld, mf + '.data'), l['data_sha256'])
            entries.append((f'{key}/{mf}.data', os.path.join(ld, mf + '.data'), 'external_data'))
        tb = toks[key]
        if not tb or not os.path.isfile(tb):
            raise KitError(f'{key}: compact tokenizer missing')
        shutil.copyfile(tb, os.path.join(ld, 'tokenizer.bin'))
        tsha = sha256(os.path.join(ld, 'tokenizer.bin'))
        entries.append((f'{key}/tokenizer.bin', os.path.join(ld, 'tokenizer.bin'), 'tokenizer'))
        m['app']['tokenizer'] = {'file': 'tokenizer.bin', 'sha256': tsha, 'source_sha256': l['tokenizer_json_sha256']}
        m['files'] = {m['app']['model']: m['files'][m['app']['model']]}
        m['status'] = str(m.get('status', '')) + ' | phone copy: app.tokenizer = compact tokenizer.bin (tools/dev/android/drop-in-model.sh)'
        mname = os.path.basename(l['manifest'])
        with open(os.path.join(ld, mname), 'w', encoding='utf-8') as f:
            json.dump(m, f, indent=1, ensure_ascii=False)
            f.write('\n')
        entries.insert(0, (f'{key}/{mname}', os.path.join(ld, mname), 'manifest'))
        index_layers[key] = {
            'student': l['student'], 'manifest': f'{key}/{mname}',
            'files': [{'path': p, 'bytes': os.path.getsize(fp), 'sha256': sha256(fp), 'role': role} for p, fp, role in entries],
        }
    fake = any(l['fake'] for l in plan['layers'].values())
    index = {
        'schema': 'model-bundle-1', 'bundle': BUNDLE, 'version': plan['version'], 'placeholder': False,
        'note': ('FAKE REHEARSAL bundle (random-weight models, --allow-fake): the app refuses it except behind the debug rehearsal switch; '
                 'never hand this APK out. ' if fake else '') +
                'STUDENT-05 kit dropped in by tools/dev/android/drop-in-model.sh; do not edit by hand.',
        'source': {
            'tool': TOOL, 'fingerprint': plan['fingerprint'], 'fake': fake, 'law_pack': plan['law_pack'],
            'dropped_in_at': time.strftime('%Y-%m-%dT%H:%M:%S%z'),
            'layers': {k: {'kit_manifest': os.path.basename(l['manifest']), 'kit_manifest_sha256': l['manifest_sha256'],
                           'tokenizer_json_sha256': l['tokenizer_json_sha256'], 'arm': l['arm']} for k, l in sorted(plan['layers'].items())},
        },
        'layers': index_layers,
    }
    with open(os.path.join(bdir, 'model-bundle.json'), 'w', encoding='utf-8') as f:
        json.dump(index, f, indent=1, ensure_ascii=False)
        f.write('\n')
    verify_dir(bdir)
    total = sum(e['bytes'] for l in index_layers.values() for e in l['files'])
    print(f'staged {bdir}: {sum(len(l["files"]) for l in index_layers.values())} files, {total:,} bytes, version {plan["version"]}')


# -------------------------------------------------------------------------------------------------------------- verify
def verify_dir(bdir):
    idx = read_json(os.path.join(bdir, 'model-bundle.json'))
    if idx.get('schema') != 'model-bundle-1' or idx.get('bundle') != os.path.basename(bdir.rstrip('/')):
        raise KitError('index schema / bundle id')
    if not SAFE_NAME.match(str(idx.get('version', ''))):
        raise KitError('index version is not a safe name')
    listed = {}
    for key, l in idx['layers'].items():
        roles = [f['role'] for f in l['files']]
        if roles.count('model') != 1 or roles.count('manifest') != 1:
            raise KitError(f'{key}: exactly one model and one manifest')
        for f in l['files']:
            parts = f['path'].split('/')
            if not (2 <= len(parts) <= 4 and all(SEGMENT.match(s) for s in parts) and parts[0] == key):
                raise KitError(f'unsafe path {f["path"]}')
            listed[f['path']] = f
    present = set()
    for dp, dn, fn in os.walk(bdir):
        for n in fn:
            rel = os.path.relpath(os.path.join(dp, n), bdir)
            if rel != 'model-bundle.json':
                present.add(rel)
    if present != set(listed):
        raise KitError(f'not listed {sorted(present - set(listed))}; listed but missing {sorted(set(listed) - present)}')
    for p, f in listed.items():
        fp = os.path.join(bdir, p)
        if os.path.getsize(fp) != f['bytes'] or sha256(fp) != f['sha256']:
            raise KitError(f'{p}: size / sha256 differ from the index')
    return idx


def main():
    import argparse
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest='cmd', required=True)
    i = sub.add_parser('inspect'); i.add_argument('kit'); i.add_argument('--law-pack', required=True); i.add_argument('--plan', required=True)
    i.add_argument('--allow-fake', action='store_true'); i.add_argument('--l1-arm'); i.add_argument('--l2-arm'); i.add_argument('--l1-only', action='store_true')
    v = sub.add_parser('view'); v.add_argument('plan'); v.add_argument('out')
    s = sub.add_parser('assemble'); s.add_argument('plan'); s.add_argument('stage'); s.add_argument('--tok-l1', required=True); s.add_argument('--tok-l2')
    c = sub.add_parser('verify'); c.add_argument('bundle')
    f = sub.add_parser('fingerprint'); f.add_argument('bundle')
    a = ap.parse_args()
    try:
        if a.cmd == 'inspect':
            inspect(a)
        elif a.cmd == 'view':
            view(a.plan, a.out)
        elif a.cmd == 'assemble':
            assemble(a)
        elif a.cmd == 'verify':
            idx = verify_dir(os.path.abspath(a.bundle))
            print(f'bundle OK: version {idx["version"]}, placeholder {idx.get("placeholder", False)}')
        elif a.cmd == 'fingerprint':
            p = os.path.join(a.bundle, 'model-bundle.json')
            print(((read_json(p).get('source') or {}).get('fingerprint') or '') if os.path.isfile(p) else '')
    except KitError as e:
        die(str(e))


if __name__ == '__main__':
    main()
