package ru.polaroid.story;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CraterGeometryTest {
    @Test
    void impactHasDeepCenterTerracedBowlBrokenRimAndScatter() {
        long seed = 0x4D43414D455241L;
        assertEquals(CraterGeometry.MAX_DEPTH, CraterGeometry.bowlDepth(0, 0, seed));
        assertEquals(0, CraterGeometry.bowlDepth(CraterGeometry.BOWL_RADIUS + 1, 0, seed));
        assertEquals(0, CraterGeometry.rimHeight(0, 0, seed));
        assertTrue(CraterGeometry.debrisHeight(0, 0, seed) == 0);
        boolean hasRaisedRim = false;
        boolean hasScatteredDebris = false;
        for (int x = -CraterGeometry.RIM_RADIUS; x <= CraterGeometry.RIM_RADIUS; x++) {
            for (int z = -CraterGeometry.RIM_RADIUS; z <= CraterGeometry.RIM_RADIUS; z++) {
                hasRaisedRim |= CraterGeometry.rimHeight(x, z, seed) > 0;
                hasScatteredDebris |= CraterGeometry.debrisHeight(x, z, seed) > 0;
            }
        }
        assertTrue(hasRaisedRim);
        assertTrue(hasScatteredDebris);
    }

    @Test
    void generatedProfileAlwaysStaysWithinWorldEditBounds() {
        for (long seed = 0; seed < 32; seed++) {
            for (int x = -10; x <= 10; x++) {
                for (int z = -10; z <= 10; z++) {
                    assertTrue(CraterGeometry.bowlDepth(x, z, seed) >= 0);
                    assertTrue(CraterGeometry.bowlDepth(x, z, seed) <= CraterGeometry.MAX_DEPTH);
                    assertTrue(CraterGeometry.rimHeight(x, z, seed) >= 0);
                    assertTrue(CraterGeometry.rimHeight(x, z, seed) <= 2);
                    assertTrue(CraterGeometry.debrisHeight(x, z, seed) >= 0);
                    assertTrue(CraterGeometry.debrisHeight(x, z, seed) <= 1);
                }
            }
        }
    }
}
