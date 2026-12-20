"""Build the native installer on a Windows or macOS runner. Requires a JDK and Maven."""
from pathlib import Path
import os, platform, shutil, subprocess, sys, tempfile, uuid

name = 'Spring Transaction Analyzer'
slug = 'spring-transaction-analyzer'
main = 'transactions.DesktopApp'
target = sys.argv[1]
windows = sys.platform == 'win32'
ext = 'exe' if windows else 'dmg'
arch = 'arm64' if platform.machine().lower() in ('aarch64','arm64') else 'x64'
assert target == ('windows-' if windows else 'macos-') + arch
jdk = Path(os.environ['JAVA_HOME'])/'bin'
def run(*args, **kw):
    subprocess.run([str(s) for s in args],check=True,**kw)

output = Path('installers')
output.mkdir(exist_ok=True)
with tempfile.TemporaryDirectory() as tmp:
    work = Path(tmp)
    jars = work/'input'
    jars.mkdir()
    original = Path('target')/('spring-transaction-analyzer.jar')
    jar = jars/(slug+'.jar')
    shutil.copyfile(original,jar)
    shutil.copyfile('LICENSE',jars/'LICENSE.txt')
    if Path('desktop/DesktopApp.java').is_file():
        classes = work/'classes'
        classes.mkdir()
        run(jdk/'javac','--release','17','-encoding','UTF-8','-cp',jar,'-d',classes,'desktop/DesktopApp.java')
        run(jdk/'jar','--update','--file',jar,'-C',classes,'.')
    icon = Path('.')/('desktop.ico' if windows else 'desktop.icns')
    run(jdk/'jpackage','--type','app-image','--name',name,'--vendor','Toufik Mazy',
        '--app-version','1.0.0','--input',jars,'--main-jar',jar.name,'--main-class',main,
        '--add-modules','java.se,jdk.unsupported,jdk.zipfs,jdk.crypto.ec,jdk.charsets,jdk.localedata,jdk.management',
        '--jlink-options','--strip-debug --no-man-pages --no-header-files',
        '--icon',icon,'--dest',work/'image')
    image = work/'image'/(name if windows else name+'.app')
    # Test the actual bundled runtime and jar, with no system Java dependency.
    runtime = image/'runtime/bin/java.exe' if windows else image/'Contents/runtime/Contents/Home/bin/java'
    installed_jar = image/('app' if windows else 'Contents/app')/jar.name
    assert (image/(name+'.exe') if windows else image/'Contents/MacOS'/name).is_file()
    run(runtime,'-cp',installed_jar,main,'--help' if slug=='hql-sql-converter' else '--self-test',timeout=120)
    options = ['--win-menu','--win-shortcut','--win-per-user-install','--win-dir-chooser',
               '--win-upgrade-uuid',str(uuid.uuid5(uuid.NAMESPACE_URL,'https://mazytoufik.com/projets/'+slug))] if windows else []
    run(jdk/'jpackage','--type',ext,'--name',name,'--app-version','1.0.0','--vendor','Toufik Mazy',
        '--app-image',image,'--dest',work/'packages',*options)
    package, = (work/'packages').glob('*.'+ext)
    if windows:
        with package.open('rb') as exe:
            assert exe.read(2)==b'MZ'
    else:
        run('hdiutil','verify',package)
    shutil.copyfile(package,output/(slug+'-'+target+'.'+ext))
