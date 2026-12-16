"""Standalone acceptance gate. No database or running service is contacted."""
from pathlib import Path
import os, sys, re, hashlib, subprocess as sp, zipfile, tempfile, json
from import_standalone import ROOT,PROJECTS,PRIVATE

os.umask(0o077)
if ROOT.resolve()!=ROOT or Path(__file__).resolve().parent!=ROOT/'deploy'/'migration': raise RuntimeError('location')
F=ROOT/'yanwei-platform/frontend'; B=F.parent/'backend'; H=ROOT/'ai-hub'
for d in (H,F,B,F/'dist',B/'target',H/'node_modules',F/'node_modules'):
    if d.resolve()!=d or not d.is_dir():raise RuntimeError(d)
tmp=Path(tempfile.mkdtemp(prefix='verify-standalone-',dir=ROOT))
env=dict(PATH=os.environ['PATH'],HOME=str(tmp),TMPDIR=str(tmp),XDG_CACHE_HOME=str(tmp/'cache'),XDG_CONFIG_HOME=str(tmp/'config'),XDG_DATA_HOME=str(tmp/'data'),CI='true',PNPM_HOME=str(tmp/'pnpm'),npm_config_cache=str(tmp/'npm'),npm_config_userconfig='/dev/null',NODE_DISABLE_COMPILE_CACHE='1',GIT_CEILING_DIRECTORIES=str(ROOT))

def check(d,*cmd):
    r=sp.run(cmd,cwd=d,env=env,capture_output=True,timeout=420,text=True,errors='replace')
    lines=(r.stdout+'\n'+r.stderr).splitlines()
    print(d.name,cmd[0],r.returncode)
    for line in dict.fromkeys([l for l in lines if re.search(r'failed|error|cannot|missing|ENOENT',l,re.I)][:8]+lines[-6:]):
        if not PRIVATE.search(line) and not re.search('secret|password|token',line,re.I):print(line[:220])
    return r.returncode==0

def mapping():
    jar,=(B/'target').glob('yanwei-platform-*.jar')
    with zipfile.ZipFile(jar) as z:
        names=z.namelist();root='BOOT-INF/classes/'
        for p in names:
            if p.startswith((root,'BOOT-INF/lib/')) and p.endswith(('.class','.jar')):
                if '..' in Path(p).parts:raise ValueError('jar paths')
                z.extract(p,tmp)
        entities=[s[len(root):-6].replace('/','.') for s in names if s.startswith(root+'com/yanwei/') and '/domain/' in s and s.endswith('.class') and b'TableId;' in z.read(s)]
        print('PG configuration included:',root+'application.properties' in names)
    src=tmp/'KeyCheck.java'
    with src.open('x') as f:f.write('''import com.baomidou.mybatisplus.annotation.*;
import com.baomidou.mybatisplus.core.*;
import com.baomidou.mybatisplus.core.metadata.*;
import org.apache.ibatis.builder.MapperBuilderAssistant;
class KeyCheck {
  public static void main(String[] args) throws Exception {
    int count=0;
    for (String name:args) {
      var type=Class.forName(name);
      var assistant=new MapperBuilderAssistant(new MybatisConfiguration(),name);
      assistant.setCurrentNamespace(name);
      var info=TableInfoHelper.initTableInfo(assistant,type);
      if(info.getIdType()!=IdType.AUTO) continue;
      if(!"id".equals(info.getKeyColumn()) || !"id".equals(info.getKeyProperty())) throw new AssertionError(name);
      count++;
    }
    if(count!=27)throw new AssertionError(count);
    System.out.println("PASS: MyBatis-Plus AUTO column and property id: "+count);
  }
}''')
    cp=str(tmp/'BOOT-INF/classes')+':'+str(tmp/'BOOT-INF/lib/*')
    return check(tmp,'javac','-J-XX:-UsePerfData','-proc:none','-cp',cp,str(src)) and check(tmp,'java','-XX:-UsePerfData','-cp',cp+':.','KeyCheck',*entities)

def web():
    # Exclude the unused drawing and prefilled sample fields only when the file is our exact import.
    for rel in ('packages/order/OrderDetail.vue','packages/archive/DrawMatch.vue','packages/archive/drawings/w1713.js'):
        p=F/'src'/rel
        if not p.exists():continue
        raw=PROJECTS['yanwei-platform']/'frontend/src'/rel
        if p.resolve()!=p or raw.resolve()!=raw or p.stat().st_nlink!=1 or raw.stat().st_nlink!=1:raise ValueError(rel)
        text=raw.read_text(); before=p.read_text()
        if rel.endswith('w1713.js'):
            if before!=text:raise FileExistsError(p)
            if any(re.search('W1713_SVG|drawings/w1713',f.read_text()) for f in (F/'src').rglob('*') if f!=p and f.suffix in ('.js','.vue')):raise ValueError('review drawing import')
            p.unlink();continue
        updated=re.sub(r'const newLine = reactive\(\{ dwgNo: [^\n]+',"const newLine = reactive({ dwgNo: '', name: '', spec: '', material: '', qty: 1, dueDate: '' })",text)
        updated=re.sub(r'const trial = reactive\(\{ dwg: [^\n]+',"const trial = reactive({ dwg: '', material: '' })",updated).replace("const packKw = ref('HC-5-2001')","const packKw = ref('')")
        if updated==before:continue
        if before!=text:raise FileExistsError(p)
        p.write_text(updated)
    if not check(F,'npm','run','build','--','--config','vite.standalone.mjs'):return False
    page=(F/'dist/index.html').read_text(); asset,=re.findall(r'src="(/assets/[^"/]+\.js)"',page)
    js=(F/'dist'/asset[1:]).read_bytes();print('independent UI',asset,'sha256',hashlib.sha256(js).hexdigest()[:16]);return b'W1713_SVG' not in js

def hub():
    src=PROJECTS['ai-hub']
    cfg=(H/'scripts/client-build-environment.ts').read_text()
    match=re.search(r'''CLIENT_COMMIT_HASH_VARIABLE\s*=\s*['"]([A-Z_0-9]+)['"]''',cfg)
    if src.resolve()!=src or not match: print('no explicit revision hook');return False
    # Build metadata only: never copy git state, never invent a commit.
    if (src/'.git').is_symlink() or not (src/'.git').is_dir():print('no source repository metadata');return False
    q=sp.run(['git','--no-optional-locks','rev-parse','--verify','HEAD'],cwd=src,env={**env,'GIT_CONFIG_NOSYSTEM':'1','GIT_CEILING_DIRECTORIES':str(src.parent)},capture_output=True,text=True)
    if q.returncode or not re.fullmatch(r'[a-f0-9]{40}',q.stdout.strip()):print('no verified source revision');return False
    env[match[1]]=q.stdout.strip();print('source revision supplied via',match[1])
    return check(H,'pnpm','run','build')

if __name__=='__main__':
    print('independent backend configuration complete:',all(os.environ.get('PGSQL_YANWEI_'+k,'').strip() for k in ('HOST','PORT','DATABASE','USER','PASSWORD','ENTER_ID')))
    for gate in (mapping,web,hub):
        try:print(gate.__name__,gate())
        except Exception as e:print(gate.__name__,type(e).__name__)
