from pathlib import Path
import subprocess, shutil, sys
repo=Path(__file__).resolve().parent.parent/'workspace/coursier'
records=Path(__file__).resolve().parent
production=repo/'modules/paths/src/main/java/coursier/paths/CachePath.java'
xml=repo/'out/cache/jvm/2.13.16/test/testOnly.dest/test-report.xml'
def run(name, selection):
    with (records/(name+'.log')).open('w') as log:
        result=subprocess.run(['./mill','--no-server','cache.jvm[2.13.16].test.testOnly', selection],cwd=repo,stdout=log,stderr=subprocess.STDOUT)
    (records/(name+'.exit')).write_text(str(result.returncode)+'\n')
    reports=list((repo/'out/cache/jvm/2.13.16/test').glob('**/*.xml'))
    print(name,'exit',result.returncode,'reports',reports,flush=True)
    if len(reports)!=1: raise RuntimeError('Expected one XML report')
    shutil.copyfile(reports[0],records/(name+'.xml'))
    return result.returncode
original=production.read_bytes()
try:
    if sys.argv[1]=='complete-compatibility':
        production.write_bytes(subprocess.check_output(['git','show','origin/main:modules/paths/src/main/java/coursier/paths/CachePath.java'],cwd=repo))
        if run('compatibility-expanded-main-control','coursier.paths.StructureLockCompatibilityTests') != 0:
            raise RuntimeError('Unchanged main control failed')
        production.write_bytes(original)
        subprocess.run([sys.executable,str(records/'apply-compatibility-fix.py')],check=True)
    if sys.argv[1] in ('complete-compatibility','verify-fixed'):
        original=production.read_bytes()
        subprocess.run(['git','diff','--check'],cwd=repo,check=True)
        subprocess.run(['git','add','modules/paths/src/main/java/coursier/paths/CachePath.java','modules/cache/jvm/src/test/java/coursier/paths/StructureLockCompatibilityProbe.java','modules/cache/jvm/src/test/scala/coursier/paths/StructureLockCompatibilityTests.scala'],cwd=repo,check=True)
        subprocess.run(['git','commit','-m','Keep older folder monitors while preserving canonical nested ownership'],cwd=repo,check=True)
        (records/'fixed-head.txt').write_bytes(subprocess.check_output(['git','rev-parse','HEAD'],cwd=repo))
        if run('package-first-green','coursier.paths.*') != 0:
            raise RuntimeError('First fixed package run failed')
        production.write_bytes(subprocess.check_output(['git','show','1b42a9ed798cf97c5e7f6a8f078eceff632b8151:modules/paths/src/main/java/coursier/paths/CachePath.java'],cwd=repo))
        if run('compatibility-reverted-red','coursier.paths.StructureLockCompatibilityTests') == 0:
            raise RuntimeError('Reverted production did not reproduce')
        production.write_bytes(original)
        if run('package-final-green','coursier.paths.*') != 0:
            raise RuntimeError('Restored fixed package run failed')
        sys.exit(0)
    if sys.argv[1]=='expanded-red':
        sys.exit(run('compatibility-expanded-red','coursier.paths.StructureLockCompatibilityTests'))
    if sys.argv[1]=='main-control':
        production.write_bytes(subprocess.check_output(['git','show','origin/main:modules/paths/src/main/java/coursier/paths/CachePath.java'],cwd=repo))
        sys.exit(run('compatibility-main-control','coursier.paths.StructureLockCompatibilityTests'))
    if sys.argv[1]=='green':
        sys.exit(run('package-green','coursier.paths.*'))
    if sys.argv[1]=='reverted':
        production.write_bytes(subprocess.check_output(['git','show','1b42a9ed798cf97c5e7f6a8f078eceff632b8151:modules/paths/src/main/java/coursier/paths/CachePath.java'],cwd=repo))
        result=run('compatibility-reverted-red','coursier.paths.StructureLockCompatibilityTests')
        if result==0: raise RuntimeError('Reverted fix did not fail')
finally:
    production.write_bytes(original)
