"""Compile the same desktop entry point for jpackage and for the browser."""
from pathlib import Path
import os, shutil, subprocess, sys, tempfile

repo = Path(__file__).resolve().parents[1]
jdk = Path(os.environ['JAVA_HOME']) / 'bin'
target = Path(sys.argv[1]).resolve()
target.mkdir(parents=True, exist_ok=True)
slug = 'spring-transaction-analyzer'
jar = target / (slug + '.jar')
shutil.copyfile(repo / 'target/spring-transaction-analyzer.jar', jar)
shutil.copyfile(repo / 'LICENSE', target / 'LICENSE.txt')

def run(*args):
    subprocess.run([str(x) for x in args], cwd=repo, check=True)

# Keep UI dependencies out of the library, Maven plugin and CLI classpaths.
run(shutil.which('mvn'), '-B', '-q', '-ntp', '-f', 'desktop/pom.xml',
    'org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies',
    '-DincludeScope=runtime', '-DoutputDirectory=' + str(target))
libs = sorted(f.name for f in target.glob('*.jar') if f != jar)
with tempfile.TemporaryDirectory() as tmp:
    classes = Path(tmp) / 'classes'
    classes.mkdir()
    run(jdk / 'javac', '--release', '17', '-encoding', 'UTF-8',
        '-cp', target / '*', '-d', classes, 'desktop/DesktopApp.java', 'desktop/Look.java')
    manifest = Path(tmp) / 'desktop.mf'
    manifest.write_text('Class-Path: ' + ' '.join(libs) + '\n', encoding='utf-8')
    run(jdk / 'jar', '--update', '--file', jar, '--manifest', manifest,
        '-C', classes, '.', '-C', 'desktop/resources', '.')
