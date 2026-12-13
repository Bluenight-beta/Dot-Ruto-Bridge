package com.rosan.ruto.dot;

final class DotBoxProjection {
    private DotBoxProjection() {}
    static int[] toImage(int left, int top, int right, int bottom, int sw, int sh, int iw, int ih) {
        if (sw <= 0 || sh <= 0 || iw <= 0 || ih <= 0 || left < 0 || top < 0 ||
                right > sw || bottom > sh || left >= right || top >= bottom) return null;
        return new int[] {(int)((long)left * iw / sw), (int)((long)top * ih / sh),
            (int)(((long)right * iw + sw - 1) / sw), (int)(((long)bottom * ih + sh - 1) / sh)};
    }
}
