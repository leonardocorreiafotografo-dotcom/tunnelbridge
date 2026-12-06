import sys, re
sys.path.insert(0, sys.argv[1])
from strings import S
out = sys.argv[2]
def esc(s): return s.replace('\\','\\\\').replace('"','\\"').replace('$','\\$').replace('\n','\\n')
def table(idx, name):
    keys=sorted(S); chunks=[keys[i:i+80] for i in range(0,len(keys),80)]; fn=[]
    for ci,ch in enumerate(chunks):
        f=f"    private fun {name.lower()}{ci}(m: HashMap<String, String>) {{\n"
        for k in ch: f+=f'        m["{k}"] = "{esc(S[k][idx])}"\n'
        fn.append(f+"    }\n")
    calls="".join(f"{name.lower()}{ci}(this); " for ci in range(len(chunks)))
    return f"    private val {name}: Map<String, String> = HashMap<String, String>().apply {{ {calls}}}\n"+"".join(fn)
for k,v in S.items():
    n=[set(re.findall(r'\{\d\}',x)) for x in v]
    assert n[0]==n[1]==n[2], k
head=open(out).read().split("    private val PT:")[0]
open(out,'w').write(head+table(0,"PT").replace("    private val PT:","    private val PT:",1)[0:]+table(1,"EN")+table(2,"ES")+'''}

/** Atalho: texto traduzido. */
fun t(key: String, vararg args: Any?): String = I18n.t(key, *args)
''')
