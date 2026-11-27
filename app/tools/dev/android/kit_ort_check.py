#!/usr/bin/env python3
# Usage: <python with onnxruntime + numpy> -I kit_ort_check.py <bundle-dir> <golden-view-dir> [--rows 8] [--tol 0.05]
# Desktop cross-check of a staged model bundle (drop-in-model.sh step "desktop ORT"): each layer's SHIPPED model file (as staged
# for the APK) is opened with the desktop ONNX Runtime, its input / output names are compared with the manifest, and the first
# --rows decoder-golden rows (synthetic token ids, no text) are run and compared with the outputs the export job recorded:
# max |difference| per output and argmax agreement over the last axis. Desktop ORT (the venv's version), not the app's 1.31.1 on
# ARM: a reference, not a phone result. Exit 5 when a name is missing or the largest difference exceeds --tol.
import json, os, re, sys

EXAM2 = re.compile(r'exam[-_ ]?2', re.I)


def main():
    import argparse
    import numpy as np
    import onnxruntime as ort
    ap = argparse.ArgumentParser()
    ap.add_argument('bundle'); ap.add_argument('view'); ap.add_argument('--rows', type=int, default=8); ap.add_argument('--tol', type=float, default=0.05)
    a = ap.parse_args()
    for p in (a.bundle, a.view):
        if EXAM2.search(p):
            sys.exit('refused: exam-2 path')
    idx = json.load(open(os.path.join(a.bundle, 'model-bundle.json'), encoding='utf-8'))
    bad = []
    out = {'ort': ort.__version__, 'layers': {}}
    for key, layer in sorted(idx['layers'].items()):
        man = json.load(open(os.path.join(a.bundle, layer['manifest']), encoding='utf-8'))
        model = next(f for f in layer['files'] if f['role'] == 'model')
        so = ort.SessionOptions(); so.intra_op_num_threads = 4
        s = ort.InferenceSession(os.path.join(a.bundle, model['path']), so, providers=['CPUExecutionProvider'])
        ins = [i.name for i in s.get_inputs()]; outs = [o.name for o in s.get_outputs()]
        want_out = list(man['onnx']['outputs'].keys())
        for n in ('input_ids', 'attention_mask', 'start_mask'):
            if n not in ins: bad.append(f'{key}: model has no input {n}')
        for n in want_out:
            if n not in outs: bad.append(f'{key}: model has no output {n}')
        mask_type = next(i.type for i in s.get_inputs() if i.name == 'start_mask') if 'start_mask' in ins else ''
        arm = man['student']
        g = [n for n in os.listdir(a.view) if n.startswith(f'decoder-golden-student05-{key}-') and n.endswith('.jsonl') and not EXAM2.search(n)]
        res = {'model': os.path.basename(model['path']), 'inputs': ins, 'outputs': len(outs), 'rows': 0, 'max_abs_diff': 0.0, 'argmax_agree': 0, 'argmax_total': 0}
        if len(g) == 1:
            with open(os.path.join(a.view, g[0]), encoding='utf-8') as f:
                for line in f:
                    if res['rows'] >= a.rows: break
                    if not line.strip(): continue
                    r = json.loads(line)
                    ids = np.array([r['input_ids']], dtype=np.int64); T = ids.shape[1]
                    sm = np.zeros((1, T), dtype=bool); sm[0, r['start_positions']] = True
                    feeds = {'input_ids': ids, 'attention_mask': np.ones((1, T), dtype=np.int64),
                             'start_mask': sm if 'bool' in mask_type else sm.astype(np.int64)}
                    got = dict(zip(want_out, s.run(want_out, feeds)))
                    for n in want_out:
                        w = np.array(r['outputs'][n], dtype=np.float32).reshape(got[n].shape)
                        res['max_abs_diff'] = max(res['max_abs_diff'], float(np.max(np.abs(w - got[n]))))
                        if n not in ('ptr_logits', 'f10_ptr_logits'):     # pointers: compared by value only (argmax over padding is noise)
                            res['argmax_agree'] += int(np.sum(np.argmax(w, -1) == np.argmax(got[n], -1))); res['argmax_total'] += int(np.argmax(w, -1).size)
                    res['rows'] += 1
        else:
            bad.append(f'{key}: decoder golden not found in the view')
        if res['max_abs_diff'] > a.tol: bad.append(f'{key}: max |diff| {res["max_abs_diff"]:.4g} > {a.tol}')
        out['layers'][key] = res
        print(f'{key} {arm}: {res["model"]} inputs {",".join(ins)} outputs {len(outs)}; {res["rows"]} golden rows: max |diff| {res["max_abs_diff"]:.3g}, '
              f'argmax {res["argmax_agree"]}/{res["argmax_total"]} (desktop ORT {ort.__version__})')
    print('ORT_CHECK_JSON ' + json.dumps(out))
    if bad:
        for b in bad: print('  - ' + b, file=sys.stderr)
        sys.exit(5)


if __name__ == '__main__':
    main()
