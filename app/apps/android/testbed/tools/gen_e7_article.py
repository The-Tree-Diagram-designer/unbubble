# Generates the synthetic E7 probe article (fictional town, fictional words; deterministic):
#   python apps/android/testbed/tools/gen_e7_article.py apps/android/testbed/src/feed/assets/e7/article.html
# Region ids (brand, site-nav, headline, p01..p40, ad-slot-mid, aside-*, pullq, embed-1, aswift_0, comments / cmt-*,
# site-footer) are the E7 probe's structure labels (E7ProbeService); each region also has its own made-up word
# (Brandmoor, Navquessa, Headwick, one per paragraph, Adbellow, Asidmorrin, Pullquorn, Embedwick, Aswiftel, Commoxley,
# Footharrow) so a counter can attribute relay text to a region without printing it. A21 review additions: an UNNAMED
# <aside> inside the article after p25 (id "pullq", no id word: shows which chromeRole Blink gives it), an ad iframe
# id "aswift_0" (AdSense's id pattern) after p27, and an inline link inside p05 and p26 (every text piece of those
# paragraphs keeps the paragraph's own word).
import html, sys
out = sys.argv[1]
on = ["Tam","Bel","Cor","Dun","Fal","Gar","Hol","Kel","Lor","Mar","Nor","Pel","Quin","Ros","Sel","Tor","Ul","Var","Wen","Yar"]
off = ["berly","wick","moor","ford","stead","holm","ridge","combe"]
words = []
for i in range(40):
    words.append(on[i % 20] + off[(i // 20) * 3 + (i % 3)])
assert len(set(words)) == 40
assets = ["footbridge","library roof","tram stop","water main","school gym","bus shelter","sports field","clock tower"]
LINKED = (5, 26)
def para(i):
    w = words[i-1]
    a = assets[i % len(assets)]
    return (f"{w} ward notes, part {i}: the Velmora council said the {a} on {w} Street was repaired in {3 + i % 9} weeks, "
            f"and the transport office expects {200 + 37 * i} daily users by next spring. "
            f"Engineers in {w} reported that {10 + (i * 7) % 85} percent of the planned work is already finished.")
def para_html(i):
    if i not in LINKED:
        return html.escape(para(i))
    w = words[i-1]
    a = assets[i % len(assets)]
    return (html.escape(f"{w} ward notes, part {i}: the Velmora council said the {a} on {w} Street was repaired in {3 + i % 9} weeks; see the ")
            + f'<a href="#">{html.escape(f"{w} Linkmere map")}</a>'
            + html.escape(f" for the {w} route. The transport office expects {200 + 37 * i} daily users in {w} by next spring."))
P = []
P.append('<!doctype html>\n<!-- E7 probe page. SYNTHETIC: a fictional town, fictional words. Generated; ids are the probe\'s structure labels. -->')
P.append('<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">')
P.append('<title>E7 synthetic article</title>')
P.append('<style>body{margin:0;font:18px/1.5 sans-serif;color:#222;background:#fff}header,footer{background:#eef;padding:8px 16px}'
         'nav a{display:inline-block;margin:4px 10px 4px 0}main{padding:0 16px}h1{font-size:26px}p{margin:0 0 16px}'
         'aside{border-left:4px solid #99c;padding:4px 12px;margin:0 0 16px;background:#f6f6ff}'
         '#ad-slot-mid{background:#fee;padding:12px;margin:0 0 16px}iframe{width:100%;height:160px;border:1px solid #ccc;margin:0 0 16px}'
         '#comments{border-top:2px solid #ccc;margin-top:24px}#comments article{padding:8px 0;border-bottom:1px solid #eee}</style></head><body>')
P.append('<header id="site-header"><div id="brand">The Velmora Brandmoor Ledger</div>')
P.append('<nav id="site-nav" aria-label="Sections">' + ''.join(f'<a id="nav-{k}" href="#">Navquessa {s}</a>' for k, s in enumerate(["World","Town","Business","Science","Sport","Weather"], 1)) + '</nav></header>')
P.append('<main id="content"><article id="story"><h1 id="headline">Velmora council publishes the Headwick river works report</h1>')
for i in range(1, 41):
    P.append(f'<p id="p{i:02d}">{para_html(i)}</p>')
    if i == 18:
        P.append('<div id="ad-slot-mid"><div>Advertisement: Adbellow sofas are half price this week, says the Adbellow store.</div></div>')
    if i == 20:
        P.append('<aside id="aside-box" aria-label="Related"><h2 id="aside-title">Asidmorrin timeline</h2>'
                 '<p id="aside-1"><a href="#">Asidmorrin: how the bridge plan began in the spring.</a></p>'
                 '<p id="aside-2"><a href="#">Asidmorrin: the council budget vote, explained.</a></p></aside>')
    if i == 22:
        srcdoc = html.escape('<p id="embed-p">Embedwick note: the Velmora archive keeps the original survey maps from the first plan.</p>')
        P.append(f'<iframe id="embed-1" title="Embedded note" srcdoc="{srcdoc}"></iframe>')
    if i == 25:
        P.append('<aside id="pullq"><p>Pullquorn: the river works are on time, a council aide told the Ledger.</p></aside>')
    if i == 27:
        srcdoc = html.escape('<p id="adf-p">Aswiftel garden chairs: two for one, only this week at the Aswiftel store.</p>')
        P.append(f'<iframe id="aswift_0" srcdoc="{srcdoc}"></iframe>')
P.append('</article>')
P.append('<section id="comments" aria-label="Comments"><h2 id="comments-title">Commoxley comments</h2>')
for k in range(1, 5):
    P.append(f'<article id="cmt-{k}"><p>Commoxley reader {k} says the new bench count in the report seems too high to them.</p></article>')
P.append('</section></main>')
P.append('<footer id="site-footer"><p id="foot-1">Footharrow: the Velmora Ledger, contact and imprint.</p></footer>')
P.append('</body></html>\n')
open(out, 'w', encoding='utf-8', newline='\n').write('\n'.join(P))
print(len(words), "paragraph words")
