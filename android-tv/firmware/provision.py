"""仅在已授权的装机工位对显式指定的盒子制备。不会自动发现设备、刷机、调拨或访问 CMS。"""
import argparse
import re
import subprocess
from pathlib import Path


def collect(adb, serials):
    if not 1 <= len(serials) <= 200 or len(set(serials)) != len(serials):
        raise ValueError('每批指定 1 至 200 台不同的设备')
    numbers = []
    for index, serial in enumerate(serials, 1):
        command = [adb, '-s', serial, 'shell', 'content', 'call', '--uri',
                   'content://com.bj.qmj.boxidentity', '--method', 'provision']
        pair = []
        for _ in range(2):
            result = subprocess.run(command, capture_output=True, timeout=30)
            matches = re.findall(rb'\bboxNo=([0-9a-f]{64})(?=[,}\s])', result.stdout)
            if result.returncode or len(matches) != 1:
                raise ValueError(f'第 {index} 台制备失败或未返回有效指纹，请核查设备及系统预装组件')
            pair.append(matches[0].decode('ascii'))
        if pair[0] != pair[1]:
            raise ValueError(f'第 {index} 台两次指纹不一致，停止入库')
        if pair[0] in numbers:
            raise ValueError(f'第 {index} 台与第 {numbers.index(pair[0]) + 1} 台指纹重复，隔离核查')
        numbers.append(pair[0])
    return numbers


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', default='adb', help='工位 adb 程序路径')
    parser.add_argument('--out', type=Path, required=True, help='新建纯文本清单，每行一个指纹')
    parser.add_argument('--device', action='append', required=True, help='指定授权设备的 adb 序列号，可重复传入')
    args = parser.parse_args()
    if args.out.exists() or not args.out.parent.is_dir():
        parser.error('请指定已有目录下的新文件，不覆盖历史清单')
    try:
        batch = collect(args.adb, args.device)
        with args.out.open('x', encoding='ascii') as output:
            output.write('\n'.join(batch) + '\n')
    except ValueError as error:
        parser.error(str(error))
    except (OSError, subprocess.TimeoutExpired):
        parser.error('请检查 adb 连接、工位权限与输出目录；已制备的设备可复读')
    print(f'已生成 {len(batch)} 台盒号清单，请按设备输入顺序核验并在后台按批入库。')
