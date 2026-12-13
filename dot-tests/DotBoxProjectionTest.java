package com.rosan.ruto.dot;

import java.util.Arrays;
public class DotBoxProjectionTest {
    private static void check(int[] actual, int[] expected) {
        if (!Arrays.equals(actual, expected)) throw new AssertionError(Arrays.toString(actual));
    }

    public static void main(String[] args) {
        check(DotBoxProjection.toImage(0,0,1080,2400,1080,2400,576,1280), new int[]{0,0,576,1280});
        check(DotBoxProjection.toImage(540,1200,810,1800,1080,2400,576,1280), new int[]{288,640,432,960});
        check(DotBoxProjection.toImage(1200,540,1800,810,2400,1080,1280,576), new int[]{640,288,960,432});
        check(DotBoxProjection.toImage(1079,2399,1080,2400,1080,2400,576,1280), new int[]{575,1279,576,1280});
        check(DotBoxProjection.toImage(180,400,540,1200,720,1600,576,1280), new int[]{144,320,432,960});
        check(DotBoxProjection.toImage(0,0,1081,2400,1080,2400,576,1280), null);
        System.out.println("PASS: portrait, landscape, 720, edge pixel, and invalid bounds.");
    }
}
