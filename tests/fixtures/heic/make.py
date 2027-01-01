import struct, subprocess, sys, os
out = sys.argv[1]
os.chdir(out)
run = lambda *a: subprocess.run(a, check=True)

def s15(v): return struct.pack('>i', round(v * 65536))
def xyz(x, y, z): return b'XYZ \0\0\0\0' + s15(x) + s15(y) + s15(z)
def text(tag, s):
    if tag == b'desc':
        return b'desc\0\0\0\0' + struct.pack('>I', len(s) + 1) + s.encode() + b'\0' + bytes(4 + 4 + 2 + 1 + 67)
    return b'text\0\0\0\0' + s.encode() + b'\0'
def curve(): return b'curv\0\0\0\0' + struct.pack('>IH', 1, int(2.2 * 256))
def p3_profile():
    tags = [
        (b'desc', text(b'desc', 'Fixture P3')), (b'cprt', text(b'cprt', 'No copyright')),
        (b'wtpt', xyz(0.9642, 1.0, 0.8249)),
        (b'rXYZ', xyz(0.5151, 0.2412, -0.0011)), (b'gXYZ', xyz(0.2920, 0.6922, 0.0419)),
        (b'bXYZ', xyz(0.1571, 0.0666, 0.7841)),
        (b'rTRC', curve()), (b'gTRC', curve()), (b'bTRC', curve()),
    ]
    table, data = b'', b''
    start = 128 + 4 + 12 * len(tags)
    for sig, body in tags:
        table += sig + struct.pack('>II', start + len(data), len(body))
        data += body + bytes(-len(body) % 4)
    size = start + len(data)
    head = struct.pack('>I4sI4s4s4s', size, b'\0\0\0\0', 0x02100000, b'mntr', b'RGB ', b'XYZ ')
    head += struct.pack('>6H', 2027, 1, 1, 0, 0, 0) + b'acsp' + bytes(28) + s15(0.9642) + s15(1.0) + s15(0.8249)
    head += bytes(128 - len(head))
    return head + struct.pack('>I', len(tags)) + table + data

halves = ['magick', '-size', '64x48', 'xc:rgb(200,100,50)', '-fill', 'rgb(50,100,200)', '-draw', 'rectangle 32,0 63,47', '-depth', '8']
run(*halves, '-strip', 'PNG24:halves.png')
run('heif-enc', '-q', '95', '-o', 'halves.heic', 'halves.png')
run('heif-enc', '-q', '95', '--rotate-cw', '90', '-o', 'rotated.heic', 'halves.png')
run('heif-enc', '-q', '95', '--colour_primaries', '12', '--transfer_characteristic', '13', '-o', 'p3-nclx.heic', 'halves.png')
run('heif-enc', '-q', '95', '--colour_primaries', '9', '--transfer_characteristic', '16', '-o', 'hdr.heic', 'halves.png')

open('p3.icc', 'wb').write(p3_profile())
run(*halves, '-profile', 'p3.icc', 'PNG24:icc.png')
run('heif-enc', '-q', '95', '-o', 'p3-icc.heic', 'icc.png')

# A JPEG with an EXIF block that names a camera and a place, both made up.
run('magick', 'halves.png', '-quality', '95', 'exif.jpg')
def entry(tag, typ, count, value): return struct.pack('<HHI', tag, typ, count) + value
make = b'FIXTURE-CAMERA\0'
ifd0_at = 8
ifd0_len = 2 + 2 * 12 + 4
make_at = ifd0_at + ifd0_len
gps_at = make_at + len(make) + 1
gps_len = 2 + 2 * 12 + 4
lat_at = gps_at + gps_len
tiff = b'II*\0' + struct.pack('<I', ifd0_at)
tiff += struct.pack('<H', 2) + entry(0x010f, 2, len(make), struct.pack('<I', make_at)) + entry(0x8825, 4, 1, struct.pack('<I', gps_at)) + bytes(4)
tiff += make + b'\0'
tiff += struct.pack('<H', 2) + entry(1, 2, 2, b'N\0\0\0') + entry(2, 5, 3, struct.pack('<I', lat_at)) + bytes(4)
tiff += struct.pack('<6I', 12, 1, 34, 1, 56, 1)
app1 = b'Exif\0\0' + tiff
jpg = open('exif.jpg', 'rb').read()
open('exif.jpg', 'wb').write(jpg[:2] + b'\xff\xe1' + struct.pack('>H', len(app1) + 2) + app1 + jpg[2:])
run('heif-enc', '-q', '95', '-o', 'exif.heic', 'exif.jpg')

run('magick', '-size', '64x64', 'xc:none', '-fill', 'rgb(200,100,50)', '-draw', 'rectangle 0,0 31,63', 'PNG32:alpha.png')
run('heif-enc', '-q', '95', '-o', 'alpha.heic', 'alpha.png')

run('magick', '-size', '192x128', 'xc:rgb(200,100,50)', '-fill', 'rgb(50,100,200)', '-draw', 'rectangle 96,0 191,127', 'PNG24:wide.png')
run('heif-enc', '-q', '95', '--cut-tiles', '64', '-o', 'grid.heic', 'wide.png')

# 10008 x 10000 is just over 100 megapixels; one flat colour keeps the file small.
run('magick', '-size', '10008x10000', 'xc:gray', '-depth', '8', 'PNG24:huge.png')
run('heif-enc', '-q', '30', '-o', 'huge.heic', 'huge.png')
