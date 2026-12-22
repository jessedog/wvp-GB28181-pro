#!/usr/bin/env python3
"""在临时副本运行扩展和上游录像契约测试，不改工作区、不访问摄像头。"""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET


def main():
    root = Path(__file__).resolve().parents[1]
    router = (root / 'web/src/router/index.js').read_text()
    if "import eventRecordRoutes from './eventRecord'" not in router or '...eventRecordRoutes,' not in router:
        raise SystemExit('事件录像路由接入点缺失，请检查上游合并')
    env = os.environ.copy()
    env.pop('EVENT_RECORD_LIVE_TEST', None)
    with tempfile.TemporaryDirectory(prefix='wvp-event-check-') as tmp:
        work = Path(tmp)
        pom = (root / 'pom.xml').read_text()
        (work / 'pom.xml').write_text(pom.replace('<skipTests>true</skipTests>', '<skipTests>false</skipTests>'))
        for part in ['src/main/java', 'src/test/java', '数据库/event-record']:
            shutil.copytree(root / part, work / part)
        tests = 'EventRecordTest,Mp4ProbeTest,CloudRecord*Test,RecordInfoPagingTest'
        subprocess.run(['mvn', *sys.argv[1:], '-Dtest=' + tests, 'compiler:compile',
                        'compiler:testCompile', 'surefire:test'], check=True, cwd=work, env=env)
        reports = work / 'target/surefire-reports'
        for name in ['EventRecordTest', 'Mp4ProbeTest', 'CloudRecordSessionServiceImplTest',
                     'CloudRecordServiceImplTest', 'CloudRecordSessionControllerTest', 'RecordInfoPagingTest']:
            matches = list(reports.glob('TEST-*.' + name + '.xml'))
            if not matches:
                raise SystemExit('未找到测试报告 ' + name)
            stats = ET.parse(matches[0]).getroot().attrib
            if int(stats['tests']) == 0 or any(int(stats[k]) for k in ('skipped', 'failures', 'errors')):
                raise SystemExit('未完整通过 ' + name)
    print('事件录像与上游录像契约测试通过')


if __name__ == '__main__':
    main()
