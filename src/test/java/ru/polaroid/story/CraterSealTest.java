package ru.polaroid.story;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;

class CraterSealTest {
    @Test
    void obsidianPerimeterSeparatesCraterFromSurroundingWaterEvenDiagonally() {
        int extent = 16;
        for (int[][] directions : new int[][][]{
                {{1, 0}, {-1, 0}, {0, 1}, {0, -1}},
                {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}}
        }) {
            Set<Long> reached = new HashSet<>();
            ArrayDeque<int[]> queue = new ArrayDeque<>();
            queue.add(new int[]{extent, extent});
            reached.add(key(extent, extent));
            while (!queue.isEmpty()) {
                int[] current = queue.removeFirst();
                for (int[] direction : directions) {
                    int x = current[0] + direction[0], z = current[1] + direction[1];
                    if (Math.abs(x) > extent || Math.abs(z) > extent
                            || CraterGeometry.isSealRingBlock(x, z) || !reached.add(key(x, z))) continue;
                    queue.addLast(new int[]{x, z});
                }
            }
            assertFalse(reached.contains(key(0, 0)), "water path must not reach the bowl");
        }
    }

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }
}
