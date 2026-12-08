package org.supply.app;
import org.junit.Test;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import static org.junit.Assert.*;
import static org.supply.app.DcReporter.*;

public class RegenLimitationReportTest {
    private TrainResult sample(double request,double delta) {
        var r=new TrainResult();r.pReqW=request;r.pDeltaW=delta;r.uV=750.0;
        r.sectionId="101";r.trackId="N";r.positionM=10.0;return r;
    }
    @Test public void separatesTractionAndBrakingAndHonoursThreshold() throws Exception {
        var ticks=new LinkedHashMap<Double,TrainResult>();
        ticks.put(0.0,sample(-20000,-3000));ticks.put(1.0,sample(-20000,-5000));
        ticks.put(2.0,sample(-20000,-1000)); // exactly the threshold is not an event
        ticks.put(3.0,sample(20000,4000));ticks.put(5.0,sample(-20000,-6000));
        ticks.put(6.0,sample(20000,-4000)); // an oversupply during traction is not lost regeneration
        var periods=ReportWorkbookWriter.collectDeviationPeriods(Map.of("T",ticks));
        assertEquals(3,periods.size());
        assertEquals(DeviationType.REGEN_LIMITATION,periods.get(0).type);
        assertEquals(2,periods.get(0).sampleCount);
        assertEquals(5000,periods.get(0).maxRegenLimitationW,0);
        assertNull(periods.get(0).maxPowerDeficitW);
        var sectors=ReportWorkbookWriter.summarizeSectors(periods);
        var sector=sectors.values().iterator().next();
        assertEquals(2,sector.regenLimitationPeriodCount);
        assertEquals(6000,sector.maxRegenLimitationW,0);
        assertEquals(4000,sector.maxPowerDeficitW,0);
        try(var b=new XSSFWorkbook()) {
            ReportWorkbookWriter.writeDeviationPeriodsSheet(b.createSheet("Periods"),periods);
            ReportWorkbookWriter.writeSectorSummarySheet(b.createSheet("Sectors"),sectors);
            ReportWorkbookWriter.writeThresholdSheet(b);
            assertEquals("max_regen_limitation_W",b.getSheet("Periods").getRow(0).getCell(14).toString());
            assertEquals(5000,b.getSheet("Periods").getRow(1).getCell(14).getNumericCellValue(),0);
            assertEquals(6000,b.getSheet("Sectors").getRow(1).getCell(7).getNumericCellValue(),0);
        }
    }
}
