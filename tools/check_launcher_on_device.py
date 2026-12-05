"""Verify installed public launcher assets with the phone's Android renderer.

No app preferences, user files or launcher layout are read or modified.
Usage: python -B tools/check_launcher_on_device.py --serial DEVICE
"""
import argparse
from pathlib import Path
import os
import re
import subprocess
import uuid

ROOT=Path(__file__).resolve().parents[1]

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial',required=True)
    parser.add_argument('--sdk',default=os.environ.get('ANDROID_HOME',r'C:\Android\Sdk'))
    parser.add_argument('--output',type=Path,default=ROOT/'build/launcher-icon/device')
    args=parser.parse_args()
    sdk=Path(args.sdk)
    output=args.output
    output.mkdir(parents=True,exist_ok=True)
    classes=output/'classes';classes.mkdir(exist_ok=True)
    dex=output/'dex';dex.mkdir(exist_ok=True)
    def run(command,**kwargs):return subprocess.run([str(x) for x in command],check=True,**kwargs)
    run(['javac','--release','8','-encoding','UTF-8','-cp',sdk/'platforms/android-36/android.jar','-d',classes,ROOT/'tools/device_regression/LauncherIconTest.java'])
    jar=output/'test.jar'
    run(['jar','--create','--file',jar,'-C',classes,'.'])
    run(['java','-cp',sdk/'build-tools/36.0.0/lib/d8.jar','com.android.tools.r8.D8','--release','--min-api','26','--lib',sdk/'platforms/android-36/android.jar','--output',dex,jar])
    adb=['adb','-s',args.serial]
    remote='/data/local/tmp/rustpdf-icon-'+uuid.uuid4().hex
    try:
        run(adb+['shell','mkdir','-p',remote])
        run(adb+['push',dex/'classes.dex',remote+'/test.dex'],stdout=subprocess.DEVNULL)
        command=f'CLASSPATH={remote}/test.dex app_process64 /system/bin com.rita.pdftool.LauncherIconTest {remote}'
        result=subprocess.run(adb+['shell','timeout 25 sh -c '+"'"+command+"'"],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=35)
        log=result.stdout.decode('utf-8','replace');print(log)
        (output/'device.log').write_text(log,encoding='utf-8')
        if result.returncode or 'LAUNCHER ICON COMPLETE:' not in log:raise RuntimeError('Installed launcher validation failed')
        for name in ('android-icon.png','android-themed.png'):
            present=subprocess.run(adb+['shell','test','-f',remote+'/'+name])
            if present.returncode==0:run(adb+['pull',remote+'/'+name,output/name],stdout=subprocess.DEVNULL)
    finally:
        assert re.fullmatch(r'/data/local/tmp/rustpdf-icon-[0-9a-f]{32}',remote)
        resolved=subprocess.run(adb+['shell','readlink','-f',remote],capture_output=True,text=True)
        if resolved.returncode==0 and resolved.stdout.strip()==remote:run(adb+['shell','rm','-rf',remote])
    print('Evidence:',output)

if __name__=='__main__':main()
