"""Generate synthetic HEVC 10-bit 4:2:2 HEIF fixtures.

Tools required:
  ``ffmpeg`` with ``libx265`` on ``PATH`` (needed for all modes except ``--grid``).

Usage (from anywhere, writes into ``heif/src/androidTest/assets/``):
  python3 heif/src/test/generate_fixture.py              # red-422-10bit.hif & red-422-10bit-rotated.hif
  python3 heif/src/test/generate_fixture.py --preview    # red-422-preview.hif (2400x1200)
  python3 heif/src/test/generate_fixture.py --grid       # red-422-grid.hif (2x2 grid, no ffmpeg needed)
  python3 heif/src/test/generate_fixture.py --quadrants  # quadrants-422-10bit*.hif (0/90/180/270 deg CCW)

Do NOT regenerate already-checked-in fixtures unless intentionally replacing them: different
libx265/ffmpeg versions produce different bitstream bytes for identical pixels, even under lossless=1."""
import struct
import argparse
import subprocess
import tempfile
from pathlib import Path


def box(kind, data):
    return struct.pack('>I', len(data) + 8) + kind.encode() + data


def full(kind, data, version=0):
    return box(kind, bytes([version, 0, 0, 0]) + data)


def boxes(data):
    pos = 0
    while pos + 8 <= len(data):
        size, kind = struct.unpack_from('>I4s', data, pos)
        assert size >= 8
        yield kind, data[pos + 8:pos + size]
        pos += size


def child(data, kind):
    return next(payload for name, payload in boxes(data) if name == kind)


def grid(tile, rows, columns):
    """A grid image all of whose tiles show the picture of a fixture this script wrote."""
    data = tile.read_bytes()
    meta = child(data, b'meta')[4:]
    ipco = child(child(meta, b'iprp'), b'ipco')
    config = child(ipco, b'hvcC')
    tile_width, tile_height = struct.unpack('>II', child(ipco, b'ispe')[4:12])
    _, _, _, offset, length = struct.unpack_from('>HHHII', child(meta, b'iloc'), 8)
    sample = data[offset:offset + length]
    tiles = range(2, 2 + rows * columns)
    width, height = tile_width * columns, tile_height * rows
    header = bytes([0, 0, rows - 1, columns - 1]) + struct.pack('>HH', width, height)

    def metadata(offset):
        extents = [(1, offset + len(sample), len(header))] + [(item, offset, len(sample)) for item in tiles]
        properties = [box('hvcC', config), full('ispe', struct.pack('>II', tile_width, tile_height)),
                      full('ispe', struct.pack('>II', width, height))]
        # As libheif writes them: the HEVC configuration is essential, the sizes are optional.
        associations = [(1, bytes([3]))] + [(item, bytes([0x80 | 1, 2])) for item in tiles]
        return full('meta', full('hdlr', bytes(4) + b'pict' + bytes(12) + b'\0') +
                    full('pitm', struct.pack('>H', 1)) +
                    full('iloc', bytes([0x44, 0]) + struct.pack('>H', len(extents)) +
                         b''.join(struct.pack('>HHHII', item, 0, 1, start, size) for item, start, size in extents)) +
                    full('iinf', struct.pack('>H', 1 + len(tiles)) +
                         full('infe', struct.pack('>HH', 1, 0) + b'grid\0', 2) +
                         b''.join(full('infe', struct.pack('>HH', item, 0) + b'hvc1red\0', 2) for item in tiles)) +
                    full('iref', box('dimg', struct.pack('>HH', 1, len(tiles)) +
                                     b''.join(struct.pack('>H', item) for item in tiles))) +
                    box('iprp', box('ipco', b''.join(properties)) +
                        full('ipma', struct.pack('>I', len(associations)) +
                             b''.join(struct.pack('>HB', item, len(used)) + used for item, used in associations))))

    ftyp = box('ftyp', b'heic' + bytes(4) + b'mif1heic')
    return ftyp + metadata(len(ftyp) + len(metadata(0)) + 8) + box('mdat', sample + header)


def encode_hevc_sample(ffmpeg_input_args, width, height):
    """Encode one 10-bit 4:2:2 HEVC frame with lossless x265 and extract (mdat_sample, hvcC)."""
    with tempfile.TemporaryDirectory() as tmp:
        mp4 = Path(tmp) / 'frame.mp4'
        subprocess.run([
            'ffmpeg', '-hide_banner', '-loglevel', 'error',
            *ffmpeg_input_args,
            '-frames:v', '1', '-pix_fmt', 'yuv422p10le',
            '-c:v', 'libx265', '-x265-params', 'lossless=1:log-level=error:repeat-headers=0',
            '-tag:v', 'hvc1', str(mp4),
        ], check=True)
        data = mp4.read_bytes()
        sample = child(data, b'mdat')
        node = data
        for kind in (b'moov', b'trak', b'mdia', b'minf', b'stbl', b'stsd'):
            node = child(node, kind)
        hvc1 = child(node[8:], b'hvc1')
        hvcc = child(hvc1[78:], b'hvcC')
        assert hvcc[16] & 3 == 2  # chroma_format_idc = 4:2:2
        assert hvcc[17] & 7 == 2  # bit_depth_luma_minus8 = 2
        assert hvcc[18] & 7 == 2
        return sample, hvcc


def build_heif(sample, hvcc, width, height, irot_angle=None):
    """Wrap an HEVC sample and hvcC into a single-item HEIF container with optional irot angle (1/2/3 CCW)."""
    make = b'Alpha GPS test\0'
    tiff = b'II' + struct.pack('<HIH', 42, 8, 1) + struct.pack('<HHII', 271, 2, len(make), 26) + bytes(4) + make
    exif = bytes(4) + tiff
    ftyp = box('ftyp', b'heic' + bytes(4) + b'mif1heic')
    properties = [box('hvcC', hvcc), full('ispe', struct.pack('>II', width, height)),
                  full('pixi', bytes([3, 10, 10, 10])),
                  box('colr', b'nclx' + struct.pack('>HHHB', 1, 13, 6, 0))]
    if irot_angle is not None:
        properties.append(box('irot', bytes([irot_angle])))
    iprp = box('iprp', box('ipco', b''.join(properties)) +
               full('ipma', struct.pack('>IHB', 1, 1, len(properties)) +
                    bytes(0x80 | i for i in range(1, len(properties) + 1))))

    def metadata(offset):
        return full('meta', full('hdlr', bytes(4) + b'pict' + bytes(12) + b'\0') +
                    full('pitm', struct.pack('>H', 1)) +
                    full('iloc', bytes([0x44, 0]) + struct.pack('>H', 2) +
                         struct.pack('>HHHII', 1, 0, 1, offset, len(sample)) +
                         struct.pack('>HHHII', 2, 0, 1, offset + len(sample), len(exif))) +
                    full('iinf', struct.pack('>H', 2) + full('infe', struct.pack('>HH', 1, 0) + b'hvc1red\0', 2) +
                         full('infe', struct.pack('>HH', 2, 0) + b'Exifmetadata\0', 2)) +
                    full('iref', box('cdsc', struct.pack('>HHH', 2, 1, 1))) + iprp)

    return ftyp + metadata(len(ftyp) + len(metadata(0)) + 8) + box('mdat', sample + exif)


def main():
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--preview', action='store_true', help='Generate a 2400x1200 screen-preview fixture')
    mode.add_argument('--grid', action='store_true',
                      help='Tile the picture of red-422-10bit.hif into a 2x2 grid; needs no ffmpeg')
    mode.add_argument('--quadrants', action='store_true',
                      help='Generate 128x64 four-quadrant (TL=red, TR=green, BL=blue, BR=white) fixtures for irot 0/90/180/270 CCW')
    args = parser.parse_args()
    assets = Path(__file__).parent.parent / 'androidTest' / 'assets'
    if args.grid:
        (assets / 'red-422-grid.hif').write_bytes(grid(assets / 'red-422-10bit.hif', 2, 2))
        return

    if args.quadrants:
        width, height = 128, 64
        qw, qh = width // 2, height // 2
        filter_graph = (
            f'color=c=0xFF0000:s={qw}x{qh}:d=1[tl];'
            f'color=c=0x00FF00:s={qw}x{qh}:d=1[tr];'
            f'color=c=0x0000FF:s={qw}x{qh}:d=1[bl];'
            f'color=c=0xFFFFFF:s={qw}x{qh}:d=1[br];'
            '[tl][tr]hstack=inputs=2[top];'
            '[bl][br]hstack=inputs=2[bot];'
            '[top][bot]vstack=inputs=2,format=yuv422p10le[v]'
        )
        sample, hvcc = encode_hevc_sample(['-filter_complex', filter_graph, '-map', '[v]'], width, height)
        outputs = [
            ('quadrants-422-10bit.hif', None),
            ('quadrants-422-10bit-rot90.hif', 1),
            ('quadrants-422-10bit-rot180.hif', 2),
            ('quadrants-422-10bit-rot270.hif', 3),
        ]
        for name, angle in outputs:
            (assets / name).write_bytes(build_heif(sample, hvcc, width, height, angle))
        return

    width, height = (2400, 1200) if args.preview else (128, 64)
    sample, hvcc = encode_hevc_sample(['-f', 'lavfi', '-i', f'color=c=red:s={width}x{height}:d=1'], width, height)
    outputs = [('red-422-preview.hif', None)] if args.preview else [
        ('red-422-10bit.hif', None),
        ('red-422-10bit-rotated.hif', 1),
    ]
    for name, angle in outputs:
        (assets / name).write_bytes(build_heif(sample, hvcc, width, height, angle))


if __name__ == '__main__':
    main()
