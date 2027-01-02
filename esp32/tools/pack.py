"""Deflate, as small as it gets, for what the firmware embeds: flash is short on the NSPanel. zopfli tries far more ways
to write the same data than zlib (11 KB less in all) and any browser or inflater reads it. Without it ("pip install
zopfli", in the Python PlatformIO runs in) zlib's best: that firmware works too, if it still fits."""

import zlib

try:
    import zopfli.gzip
    import zopfli.zlib
except ImportError:
    zopfli = None
    print("pack: no zopfli (pip install zopfli), the firmware is 11 KB larger")


def _zlib(data, wbits):
    """Which memLevel does best depends on the data (1.4 KB of the layout's 70)."""
    def one(level):
        z = zlib.compressobj(9, zlib.DEFLATED, wbits, level)
        return z.compress(data) + z.flush()
    return min((one(level) for level in range(5, 10)), key=len)


def _checked(packed, data, wbits):
    if zlib.decompress(packed, wbits) != data:
        raise SystemExit("pack: what was packed does not unpack to the same")
    return packed


# No time in either, so the same input gives the same bytes and nothing is relinked.
def gzip(data):
    return _checked(zopfli.gzip.compress(data, blocksplittingmax=0), data, 31) if zopfli else _zlib(data, 31)


def deflate(data):
    """With zlib's header."""
    return _checked(zopfli.zlib.compress(data, blocksplittingmax=0), data, 15) if zopfli else _zlib(data, 15)
