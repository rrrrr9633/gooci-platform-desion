"""Complete explicitly imported production modules excluded by test-name heuristics."""
from verify_standalone import H, F, ROOT, PROJECTS, env, PRIVATE, hub
import re, os, sys, pathlib
src=PROJECTS['ai-hub']
allowed={'spec.ts','local.ts','cache.ts','private.ts','test.ts','sessions.ts','mock.ts','data.ts','build.ts'}
added=[]
for group in ('packages','vendor','apps/cli'):
    for base,dirs,files in os.walk(H/group):
        dirs[:]=[d for d in dirs if d not in ('node_modules','lib','dist','target','tests','test') and not d.startswith('.') and not (pathlib.Path(base)/d).is_symlink()]
        if 'src' not in pathlib.Path(base).parts: continue
        for f in files:
            if not f.endswith(('.ts','.tsx')):continue
            file=pathlib.Path(base)/f
            if file.resolve()!=file:continue
            for name in re.findall(r'''(?:from\s+|import\s*\()['"](\./[a-z-]+\.ts)['"]''',file.read_text()):
                if name[2:] not in allowed:continue
                out=file.parent/name; old=src/out.relative_to(H)
                if out.exists() or out.resolve()!=out or old.resolve()!=old or not old.is_file() or old.stat().st_nlink!=1: continue
                with os.fdopen(os.open(old,os.O_RDONLY|os.O_NOFOLLOW),'rb') as stream:body=stream.read().decode()
                if PRIVATE.search(body) or re.search(r'\bvitest\b|node:test|\bdescribe\(',body):continue
                with out.open('x') as fd:fd.write(body)
                added.append(str(out.relative_to(H)))
print('added runtime imports',added)
print('assets ready:',(F/'dist/index.html').is_file())
print('profile web package:',[(str(f.relative_to(H))) for f in H.glob('packages/*/*/package.json') if '"profile":' in f.read_text() and 'web' in f.parent.name])
print('hub build status:')
sys.exit(0 if hub() else 1)
