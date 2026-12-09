package org.supply.loader;

import com.typesafe.config.*;
import org.junit.Test;
import org.supply.domain.*;
import org.supply.io.export.NetworkInputCsvWriter;
import java.nio.file.*;
import static org.junit.Assert.*;

public class TrainPowerLimitFactoryTest {
    private Config config(String bounds, String trains) {
        return ConfigFactory.parseString("grid {u_nominal_V=750,u_min_V=500,u_cutoff_V=600,u_max_V=900,i_train_max_A=5000,p_allow_W=0,"+bounds+"}\ntraffic.timetable.trains="+trains);
    }
    @Test public void boundsResolveIndependentlyAndExpandTrains() {
        var c=config("p_max_W=1000000,p_min_W=-500000", "[{id=we,count=2,p_max_W=2000000},{id=ew,count=1,p_min_W=-300000},{id=other,count=1}]");
        var p=new SystemParametersFactory().build(c);
        var result=new TrainPowerLimitFactory().buildForStudy(c,p);
        assertEquals(new TrainPowerLimits(2000000.0,-500000.0),result.get("we-001"));
        assertEquals(result.get("we-001"),result.get("we-002"));
        assertEquals(new TrainPowerLimits(1000000.0,-300000.0),result.get("ew"));
        assertEquals(new TrainPowerLimits(1000000.0,-500000.0),result.get("other"));
    }
    @Test public void legacyMaximumKeepsBrakingUnboundedUntilExplicitlySet() {
        var p=new SystemParametersFactory().build(config("p_train_max_W=1000000", "[]"));
        assertEquals(1000000,p.pTrainMaxW(),0);assertNull(p.pTrainMinW());
        assertEquals(-8e6,TrainPowerLimits.system(p).limit(-8e6),0);
    }
    @Test public void zeroBoundsDisableEachDirection() {
        var bounds=new TrainPowerLimits(0.0,0.0);
        assertEquals(0,bounds.limit(5e6),0);assertEquals(0,bounds.limit(-5e6),0);
    }
    @Test public void invalidSignsAndNonfiniteBoundsAreRejected() {
        for (double value : new double[]{-1,Double.NaN,Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class,()->new TrainPowerLimits(value,null));
        }
        for (double value : new double[]{1,Double.NaN,Double.NEGATIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class,()->new TrainPowerLimits(null,value));
        }
        var bad=config("p_max_W=1000", "[{id=T,count=1,p_min_W=1}]");
        assertThrows(IllegalArgumentException.class,()->new TrainPowerLimitFactory().buildForStudy(bad,new SystemParametersFactory().build(bad)));
    }
    @Test public void conflictingSystemAliasesAreRejected() {
        assertThrows(IllegalArgumentException.class,()->new SystemParametersFactory().build(config("p_max_W=1000,p_train_max_W=2000","[]")));
    }
    @Test public void systemExportAndLoadPreserveBounds() throws Exception {
        Path file=Files.createTempFile("power-system", ".csv");
        try {
            new NetworkInputCsvWriter().writeSystemParameters(config("p_max_W=1000000,p_min_W=-500000","[]"),file);
            var p=new SystemParametersLoader().load(file);
            assertEquals(1000000,p.pTrainMaxW(),0);assertEquals(-500000,p.pTrainMinW(),0);
        } finally {Files.deleteIfExists(file);}
    }
}
