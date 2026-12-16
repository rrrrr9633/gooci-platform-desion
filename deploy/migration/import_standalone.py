"""One-way source import for the standalone deployment. Never replace a file."""
from pathlib import Path
import os, re, stat, json, collections, hashlib, xml.etree.ElementTree as ET

ROOT = Path(__file__).absolute().parents[2]
# Migration inputs are separate from live applications. No external checkout is used.
PROJECTS = {name: ROOT/'deploy'/'migration-inputs'/name for name in ('yanwei-platform','ai-hub')}
DENY = set('node_modules target dist lib out coverage cache caches build logs log data uploads sessions secrets private temp tmp backup backups fixtures __fixtures__ test tests __tests__ samples examples mocks mock snapshots __snapshots__ dumps playground'.split())
CODE = set('.ts .tsx .mts .cts .mjs .js .cjs .jsx .vue .css .scss .less .html .svg .svelte .c .h .cpp .rs .sh'.split())
CONFIG = {'package.json','pnpm-workspace.yaml','pnpm-lock.yaml','package-lock.json','prebuilds.json','binding.gyp','index.html','cordis.patch.yml','cordis.yml','LICENSE','LICENSE.md'}
PRIVATE = re.compile(r'''(?i)(?:-----BEGIN [\w ]*PRIVATE KEY-----|(?:sk-|ghp_|github_pat_|npm_)[\w-]{24,}|://[^/\s:@]+:[^/\s@]+@|(?:password|secret|api[_-]?key|access[_-]?token|_authToken)["']?\s*[:=]\s*["'][\w+/.-]{8,}["']|/Users/chenhaoran/|(?:file|portal):(?:/|\.\./)|\x00)''')
SQL = re.compile(r'(?i)mysql|mariadb|on duplicate key|insert ignore|last_insert_id|`\w+`|\b(?:ifnull|group_concat|date_format|date_sub|date_add|str_to_date|find_in_set|timestampdiff|unix_timestamp|json_extract|substring_index|auto_increment)\b|collate\s+utf8|limit\s+[?\d]+\s*,')
KEY = '@TableId(value = "ID", type = IdType.AUTO)'

def okname(name):
    return not (name.startswith('.') or name.lower() in DENY or re.search(r'(?i)(?:\.|^)(?:spec|perf|test|local|private|secret|fixture|sample|backup|bak|mock)(?:\.|$)', name))

def accept(kind, p):
    path = p.as_posix()
    if kind == 'yanwei-platform':
        return (path in {'backend/pom.xml','frontend/package.json','frontend/package-lock.json','frontend/pnpm-lock.yaml','frontend/index.html'} or
                path.startswith('backend/src/main/java/com/yanwei/') and p.suffix == '.java' or
                path.startswith('backend/src/main/resources/mapper') and p.suffix == '.xml' or
                path.startswith(('frontend/src/','frontend/public/')) and p.suffix in CODE or
                bool(re.fullmatch(r'frontend/(?:tsconfig[^/]*\.json|(?:vite|postcss|tailwind)\.config\.[cm]?[jt]s)',path)))
    parts = p.parts
    if len(parts)>1 and parts[0] not in ('packages','vendor','native','scripts','patches','profiles','bundles'): return False
    if p.name in CONFIG or re.fullmatch(r'(?:tsconfig[^/]*\.json|[\w-]+\.config\.[cm]?[jt]s)',p.name): return True
    if parts[0]=='patches': return p.suffix=='.patch'
    if parts[0]=='scripts' or 'scripts' in parts: return p.suffix in CODE
    if parts[0] in ('packages','vendor','native'):
        return (any(x in parts for x in ('src','assets','public','templates','prompts','client','bin')) and
                (p.suffix in CODE or p.suffix=='.md' and any(x in parts for x in ('src','prompts','templates')) or
                 p.suffix=='.json' and any(x in parts for x in ('locales','i18n','translations'))) or
                len(parts)<=4 and p.suffix in CODE)
    return False

def pg_pom(text):
    # Retain the project's original PostgreSQL dependency version and scope.
    pg = re.findall(r'<dependency>(?:(?!</dependency>).)*?<artifactId>postgresql</artifactId>.*?</dependency>',text,re.S)
    text = re.sub(r'<profiles>.*?</profiles>', '', text, flags=re.S)
    text = re.sub(r'<!--.*?-->', '', text, flags=re.S)
    text = re.sub(r'<dependency>(?:(?!</dependency>).)*?(?:mysql|mariadb).*?</dependency>', '',text,flags=re.S|re.I)
    if '<artifactId>postgresql</artifactId>' not in text:
        dep = pg[0] if pg else '<dependency><groupId>org.postgresql</groupId><artifactId>postgresql</artifactId><scope>runtime</scope></dependency>'
        text = text.replace('</dependencies>', '    '+dep+'\n    </dependencies>',1)
    ET.fromstring(text)
    if 'org.postgresql' not in text or SQL.search(text): raise ValueError('review pom')
    return text

def transfer(name, src):
    dest=ROOT/name
    if src.resolve()!=src or not src.is_dir() or dest.resolve()!=dest: raise ValueError(name)
    stats=collections.Counter(); keys=0; digest=hashlib.sha256(); rejected=[]
    for base,dirs,files in os.walk(src,followlinks=False):
        root=Path(base); rel=root.relative_to(src)
        dirs[:]=sorted(d for d in dirs if okname(d) and not (root/d).is_symlink() and
                        (root!=src or d in (('frontend','backend') if name=='yanwei-platform' else ('packages','scripts','native','vendor','patches','profiles','bundles'))))
        for f in sorted(files):
            p=rel/f; file=root/f
            if not okname(f) or not accept(name,p): continue
            st=file.lstat()
            if not stat.S_ISREG(st.st_mode) or st.st_nlink!=1 or file.resolve()!=file or st.st_size>12000000: continue
            with os.fdopen(os.open(file,os.O_RDONLY|os.O_NOFOLLOW),'rb') as stream: raw=stream.read()
            try: text=raw.decode()
            except UnicodeError: rejected.append(str(p)); continue
            if PRIVATE.search(text): rejected.append(str(p)); continue
            if name=='yanwei-platform':
                if f=='pom.xml': text=pg_pom(text)
                if f.endswith('.java'):
                    keys+=text.count(KEY)
                    text=text.replace(KEY,KEY.replace('"ID"','"id"')).replace('；列名避开 MySQL 保留字 DELAYED','')
                if p.parts[0]=='backend' and SQL.search(text): rejected.append(str(p)); continue
            data=text.encode(); out=dest/p
            if out.resolve()!=out or out.is_symlink(): raise ValueError(p)
            out.parent.mkdir(parents=True,exist_ok=True)
            if out.exists():
                if not out.is_file() or out.stat().st_nlink!=1 or out.read_bytes()!=data: raise FileExistsError(out)
                stats['unchanged']+=1
            else:
                with out.open('xb') as stream: stream.write(data)
                stats['added']+=1
            digest.update(str(p).encode()+b'\0'+hashlib.sha256(data).digest()); stats[p.suffix]+=1
    print(name,stats,'fixed keys',keys,'rejected',len(rejected),rejected[:30],digest.hexdigest())
    return not rejected and (name!='yanwei-platform' or keys==27)

if __name__=='__main__':
    if ROOT.resolve()!=ROOT or Path(__file__).resolve().parent!=ROOT/'deploy'/'migration': raise ValueError('root')
    os.umask(0o077)
    outcomes=[transfer(n,s) for n,s in PROJECTS.items()]
    raise SystemExit(0 if all(outcomes) else 1)
