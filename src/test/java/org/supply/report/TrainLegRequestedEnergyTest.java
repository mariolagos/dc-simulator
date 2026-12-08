package org.supply.report;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.ss.usermodel.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

public class TrainLegRequestedEnergyTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final double KWH = 3600000.0;
    private static final String[] HEADERS = {"calc type", "train", "from", "to", "start position [m]",
            "end position [m]", "achieved end time [s]", "consumed energy [kWh]",
            "regenerated energy [kWh]", "net electric energy [kWh]", "mechanical energy [kWh]", "cost [SEK]"};
    private static TrainGlobal.Leg leg(double start, double end) {
        return leg("A", "B", start, end, "+0sek");
    }
    private static TrainGlobal.Leg leg(String from, String to, double start, double end, String sheet) {
        return new TrainGlobal.Leg("R", from, to, start, end,
                new TrainGlobal.Profile(Path.of("Demo_timetable_"+from+"-"+to+".xlsx"), sheet));
    }
    private static TrainLegGlobal.Tick tick(double request, double actual, double speed, double pos) {
        var t = new TrainLegGlobal.Tick(); t.requestedW=request; t.actualW=actual;
        t.route="R";t.speed=speed;t.position=pos;return t;
    }
    @Test public void runningEnergyExcludesDwellAndUsesRequestedMinusActual() {
        var samples = new TreeMap<Double, TrainLegGlobal.Tick>();
        for(int t=0;t<=3;t++) samples.put((double)t,tick(50000,40000,0,10));
        samples.put(4.0,tick(200000,195000,5,20));
        samples.put(5.0,tick(-100000,-60000,0,30));
        var p=TrainLegGlobal.integrateLeg("T",leg(3,5),samples,1);
        assertNotNull(p);
        assertEquals(200000,p.requestedConsumedJ(),0);
        assertEquals(-100000,p.requestedRegeneratedJ(),0);
        assertEquals(5000,p.devConsumedJ(),0);
        assertEquals(-40000,p.devRegeneratedJ(),0);
        var dwell=TrainLegGlobal.integrateDwell(samples,0,3,"R",1);
        assertEquals(150000,dwell.requestedJ(),0);
        assertEquals(120000,dwell.actualJ(),0);
    }
    @Test public void requestAndActualAreSplitIndependentlyWhenPowerChangesSign() {
        var s=new TreeMap<Double,TrainLegGlobal.Tick>();
        s.put(0.0,tick(0,0,0,0)); s.put(1.0,tick(-100,20,0,0));
        var p=TrainLegGlobal.integrateLeg("T",leg(0,1),s,1);
        assertEquals(0,p.requestedConsumedJ(),0); assertEquals(-100,p.requestedRegeneratedJ(),0);
        assertEquals(20,p.actualConsumedJ(),0); assertEquals(0,p.actualRegeneratedJ(),0);
        assertEquals(-20,p.devConsumedJ(),0); assertEquals(-100,p.devRegeneratedJ(),0);
    }
    @Test public void partialEndpointsAreClipped() {
        var s=new TreeMap<Double,TrainLegGlobal.Tick>();
        for(int t=0;t<=3;t++)s.put((double)t,tick(100,80,0,0));
        var p=TrainLegGlobal.integrateLeg("T",leg(.25,2.5),s,1);
        assertEquals(225,p.requestedConsumedJ(),1e-9);
        assertEquals(45,p.devConsumedJ(),1e-9);
    }
    @Test public void fractionalArrivalUsesPostArrivalStationarySample() {
        var s=new TreeMap<Double,TrainLegGlobal.Tick>();
        s.put(25260.0,tick(200000,200000,2,9));
        for(int t=25261;t<=25283;t++)s.put((double)t,tick(50000,40000,0,10));
        var d=TrainLegGlobal.integrateDwell(s,25260.2,25283,"R",1);
        assertEquals(50000*(25283-25260.2),d.requestedJ(),1e-5);
        assertEquals(40000*(25283-25260.2),d.actualJ(),1e-5);
        s.get(25270.0).speed=1.0;
        assertNull(TrainLegGlobal.integrateDwell(s,25260.2,25283,"R",1));
    }
    @Test public void missingPowerDoesNotFallBackToBaOrAssumeActualEqualsRequest() {
        var s=new TreeMap<Double,TrainLegGlobal.Tick>();
        s.put(0.0,tick(10,8,0,0));s.put(1.0,tick(10,8,0,0));
        s.put(2.0,tick(10,8,0,0));s.get(1.0).actualW=null;
        assertNull(TrainLegGlobal.integrateLeg("T",leg(0,1),s,1));
        var d=TrainLegGlobal.integrateDwell(s,0,2,"R",1);
        assertEquals(20,d.requestedJ(),0); assertNull(d.actualJ());
        s.get(1.0).actualW=8.0;s.get(1.0).requestedW=null;
        assertNull(TrainLegGlobal.integrateLeg("T",leg(0,1),s,1));
        d=TrainLegGlobal.integrateDwell(s,0,2,"R",1);
        assertNull(d.requestedJ());assertEquals(16,d.actualJ(),0);
    }
    @Test public void missingOrMovingDwellRemainsUnknown() {
        var s=new TreeMap<Double,TrainLegGlobal.Tick>();
        s.put(1.0,tick(50000,50000,0,0));s.put(2.0,tick(50000,50000,0,0));
        assertNull(TrainLegGlobal.integrateDwell(s,0,2,"R",1));
        s.put(0.0,tick(50000,50000,0,0));s.get(1.0).speed=1.0;
        assertNull(TrainLegGlobal.integrateDwell(s,0,2,"R",1));
        s.get(1.0).speed=0.0;s.remove(1.0);
        assertNull(TrainLegGlobal.integrateDwell(s,0,2,"R",1));
    }
    private Path path(String name) { return temp.getRoot().toPath().resolve(name); }
    private Path source(int headerRow) throws Exception {
        Path source=path("source.xlsx");
        try(var b=new XSSFWorkbook()) {
            var sh=b.createSheet("Summaries");var h=sh.createRow(headerRow);
            for(int i=0;i<HEADERS.length;i++)h.createCell(i).setCellValue(HEADERS[i]);
            addRow(sh,headerRow+1,"+0sek","A","B");
            addRow(sh,headerRow+2,"+0sek","B","C"); // no complete matching leg
            addRow(sh,headerRow+3,"MRT","A","B");
            if(headerRow>0)sh.createRow(0).createCell(7).setCellFormula("SUM(H5:H6)");
            b.createSheet("Other data").createRow(0).createCell(0).setCellValue("preserved");
            try(var stream=Files.newOutputStream(source)){b.write(stream);}
        }
        return source;
    }
    private static void addRow(Sheet sh,int index,String calc,String from,String to) {
        var row=sh.createRow(index);String[] v={calc,"Demo",from,to};
        for(int i=0;i<4;i++)row.createCell(i).setCellValue(v[i]);
        for(int i=4;i<HEADERS.length;i++)row.createCell(i).setCellValue(i==6?2:999);
    }
    private Path csv(boolean missingActualDwell) throws Exception {
        var text=new StringBuilder("time_s,project,scenario,base_hash,object_type,object_id,signal,value,unit,stage,iter,note\n");
        for(int t=0;t<=5;t++) {
            String[] sig={"electric_route_id","electric_route_position_m","speed_mps","p_req_W","p_W"};
            String[] val={"R",t<=3?"10":"20",t<=3?"0":"5",t<=3?"50000":t==4?"200000":"-100000",t<=3?"40000":t==4?"195000":"-60000"};
            for(int i=0;i<sig.length;i++) {
                if(missingActualDwell && t==2 && i==4)continue;
                text.append(t+",p,s,h,TRAIN,T,"+sig[i]+","+val[i]+",W,"+(i==4?"RESULT":"INPUT")+",,\n");
            }
            // Solver deviations have the same sign as the report, but energy uses p_W itself.
            text.append(t+",p,s,h,TRAIN,T,p_dev_W,999999,W,RESULT,,\n");
        }
        Path csv=path("long.csv");Files.writeString(csv,text);return csv;
    }
    private static Map<String,List<TrainGlobal.Leg>> plan(String type,boolean previous) {
        var legs=new ArrayList<TrainGlobal.Leg>();
        if(previous)legs.add(leg("Z","A",-2,0,type));
        legs.add(leg("A","B",3,5,type));return Map.of("T",legs);
    }
    private static Cell cell(Sheet sh,int row,String name) {
        for(var c:sh.getRow(0))if(name.equals(c.getStringCellValue()))return sh.getRow(row).getCell(c.getColumnIndex());
        throw new AssertionError("Missing column "+name);
    }
    private static void energy(Sheet sh,int row,String name,double joules) {
        assertEquals(joules/KWH,cell(sh,row,name).getNumericCellValue(),1e-12);
    }
    private void run(Path source,Path csv,Path out,String type,boolean previous) throws Exception {
        TrainLegGlobal.write(source,csv,out,type,1,plan(type,previous),"Demo");
    }
    @Test public void normalizedWorkbookContainsConsistentNetAndSeparatesBaData() throws Exception {
        Path src=source(3), csv=csv(false),out=path("out.xlsx");
        run(src,csv,out,"+0sek",true);run(src,csv,out,"+0sek",true);
        try(var stream=Files.newInputStream(out);var b=new XSSFWorkbook(stream)) {
            var sh=b.getSheet("Summaries");
            assertEquals("calc type",sh.getRow(0).getCell(0).getStringCellValue());
            assertEquals(3,sh.getLastRowNum());
            energy(sh,1,"requested consumed energy [kWh]",200000);
            energy(sh,1,"requested regenerated energy [kWh]",-100000);
            energy(sh,1,"dev consumed energy [kWh]",5000);
            energy(sh,1,"dev regenerated energy [kWh]",-40000);
            energy(sh,1,"requested energy before departure [kWh]",150000);
            energy(sh,1,"actual energy before departure [kWh]",120000);
            energy(sh,1,"requested net electric energy [kWh]",250000);
            energy(sh,1,"actual net electric energy [kWh]",255000);
            assertEquals(999,cell(sh,1,"BA mechanical energy [kWh]").getNumericCellValue(),0);
            assertEquals(999,cell(sh,1,"BA cost [SEK]").getNumericCellValue(),0);
            assertEquals(CellType.BLANK,cell(sh,2,"requested consumed energy [kWh]").getCellType());
            assertEquals(CellType.BLANK,cell(sh,3,"requested consumed energy [kWh]").getCellType());
            assertEquals(999,cell(b.getSheet("BA Summaries"),1,"consumed energy [kWh]").getNumericCellValue(),0);
            assertEquals("preserved",b.getSheet("Other data").getRow(0).getCell(0).getStringCellValue());
            assertEquals(1,b.getSheet("DC energy basis").getLastRowNum());
            assertTrue(b.getSheet("DC energy basis").getRow(1).getCell(5).getStringCellValue().startsWith("Requested minus actual"));
        }
    }
    @Test public void otherCalculationTypesSurviveIncrementalUpdates() throws Exception {
        Path src=source(0),csv=csv(false),out=path("out.xlsx");
        run(src,csv,out,"+0sek",true);run(src,csv,out,"MRT",true);run(src,csv,out,"+0sek",true);
        try(var stream=Files.newInputStream(out);var b=new XSSFWorkbook(stream)) {
            energy(b.getSheet("Summaries"),1,"actual net electric energy [kWh]",255000);
            energy(b.getSheet("Summaries"),3,"actual net electric energy [kWh]",255000);
            assertEquals(2,b.getSheet("DC energy basis").getLastRowNum());
        }
    }
    @Test public void unknownActualDwellOnlyBlanksActualDwellAndActualNet() throws Exception {
        Path src=source(0),csv=csv(true),out=path("out.xlsx");run(src,csv,out,"+0sek",true);
        try(var stream=Files.newInputStream(out);var b=new XSSFWorkbook(stream)) {
            var sh=b.getSheet("Summaries");energy(sh,1,"requested net electric energy [kWh]",250000);
            assertEquals(CellType.BLANK,cell(sh,1,"actual energy before departure [kWh]").getCellType());
            assertEquals(CellType.BLANK,cell(sh,1,"actual net electric energy [kWh]").getCellType());
            energy(sh,1,"dev regenerated energy [kWh]",-40000);
        }
    }
    @Test public void firstLegHasNoInventedDwellOrTotalNet() throws Exception {
        Path src=source(0),csv=csv(false),out=path("out.xlsx");run(src,csv,out,"+0sek",false);
        try(var stream=Files.newInputStream(out);var b=new XSSFWorkbook(stream)) {
            var sh=b.getSheet("Summaries");
            assertEquals(CellType.BLANK,cell(sh,1,"requested energy before departure [kWh]").getCellType());
            assertEquals(CellType.BLANK,cell(sh,1,"requested net electric energy [kWh]").getCellType());
            energy(sh,1,"requested consumed energy [kWh]",200000);
        }
    }
    @Test public void legacyOutputMigratesAndSourceMismatchDoesNotOverwrite() throws Exception {
        Path src=source(3),csv=csv(false),out=path("out.xlsx");Files.copy(src,out);
        try(var stream=Files.newInputStream(out);var legacy=new XSSFWorkbook(stream)) {
            // Legacy output had replaced BA energies and could contain diff columns.
            legacy.getSheet("Summaries").getRow(4).getCell(7).setCellValue(-7);
            legacy.getSheet("Summaries").getRow(4).getCell(8).setCellValue(-8);
            legacy.getSheet("Summaries").getRow(4).getCell(9).setCellValue(77);
            try(var save=Files.newOutputStream(out)){legacy.write(save);}
        }
        run(src,csv,out,"+0sek",true);
        byte[] before=Files.readAllBytes(out);
        try(var stream=Files.newInputStream(src);var b=new XSSFWorkbook(stream)) {
            b.getSheet("Summaries").getRow(4).getCell(7).setCellValue(123);
            try(var save=Files.newOutputStream(src)){b.write(save);}
        }
        try {run(src,csv,out,"+0sek",true);fail("Should reject changed source");}
        catch(IllegalArgumentException expected) {assertTrue(expected.getMessage().contains("differs from source"));}
        assertArrayEquals(before,Files.readAllBytes(out));
    }
    @Test public void incompleteRunningCoverageDoesNotOverwriteReport() throws Exception {
        Path src=source(0),csv=csv(false),out=path("out.xlsx");run(src,csv,out,"+0sek",true);
        byte[] before=Files.readAllBytes(out);
        Files.writeString(csv,Files.readString(csv).replaceAll("(?m)^4,[^\\n]*,p_W,[^\\n]*\\n", ""));
        try {run(src,csv,out,"+0sek",true);fail("Should require actual running power");}
        catch(IllegalArgumentException expected) {assertTrue(expected.getMessage().contains("No complete matching legs"));}
        assertArrayEquals(before,Files.readAllBytes(out));
    }
    @Test public void movementFallbackRemainsAvailableWithoutStudyConfiguration() throws Exception {
        Path src=source(0),csv=csv(false),out=path("out.xlsx");
        try(var stream=Files.newInputStream(src);var b=new XSSFWorkbook(stream)) {
            var sh=b.getSheet("Summaries");sh.getRow(1).getCell(1).setCellValue("R");
            sh.getRow(1).getCell(4).setCellValue(10);sh.getRow(1).getCell(5).setCellValue(20);
            try(var save=Files.newOutputStream(src)){b.write(save);}
        }
        TrainLegGlobal.write(src,csv,out,"+0sek",1);
        try(var stream=Files.newInputStream(out);var b=new XSSFWorkbook(stream)) {
            var sh=b.getSheet("Summaries");
            energy(sh,1,"dev consumed energy [kWh]",5000);
            energy(sh,1,"dev regenerated energy [kWh]",-40000);
            assertEquals(CellType.BLANK,cell(sh,1,"actual net electric energy [kWh]").getCellType());
        }
    }

    @Test public void movingArrivalAndDepartureBoundariesKeepFullDwellEnergy() {
        var samples = new TreeMap<Double, TrainLegGlobal.Tick>();
        for (int t = 25378; t <= 25402; t++)
            samples.put((double)t, tick(50000, 40000, 0, 1084));
        samples.get(25378.0).speed = 0.2;
        samples.get(25402.0).speed = 0.333259;
        var dwell = TrainLegGlobal.integrateDwell(samples, 25378, 25402, "R", 1);
        assertNotNull(dwell);
        assertEquals(24 * 50000, dwell.requestedJ(), 0);
        assertEquals(24 * 40000, dwell.actualJ(), 0);
        samples.get(25390.0).speed = 0.01;
        assertNull(TrainLegGlobal.integrateDwell(samples, 25378, 25402, "R", 1));
        samples.get(25390.0).speed = 0.0;
        samples.get(25390.0).position = 1090.0;
        assertNull(TrainLegGlobal.integrateDwell(samples, 25378, 25402, "R", 1));
    }
    @Test public void fractionalDwellBoundsUseAllClippedPowerIntervals() {
        var samples = new TreeMap<Double, TrainLegGlobal.Tick>();
        samples.put(0.0, tick(0, 0, 5, 9));
        samples.put(1.0, tick(100, 80, 0, 10));
        samples.put(2.0, tick(200, 160, 0, 10));
        samples.put(3.0, tick(300, 240, 5, 11));
        var dwell = TrainLegGlobal.integrateDwell(samples, 0.25, 2.5, "R", 1);
        assertNotNull(dwell);
        assertEquals(425, dwell.requestedJ(), 1e-9);
        assertEquals(340, dwell.actualJ(), 1e-9);
    }
    @Test public void zeroDwellIsZeroButPositiveDwellWithoutInteriorSampleIsUnknown() {
        var zero = TrainLegGlobal.integrateDwell(null, 3, 3, "R", 1);
        assertEquals(0, zero.requestedJ(), 0);
        assertEquals(0, zero.actualJ(), 0);
        var samples = new TreeMap<Double, TrainLegGlobal.Tick>();
        samples.put(0.0, tick(50000, 50000, 0, 10));
        samples.put(1.0, tick(50000, 50000, 0, 10));
        assertNull(TrainLegGlobal.integrateDwell(samples, 0, 1, "R", 1));
        assertNull(TrainLegGlobal.integrateDwell(samples, 0.1, 0.9, "R", 1));
    }
    @Test(expected = IllegalArgumentException.class)
    public void departureBeforeArrivalIsRejected() {
        TrainLegGlobal.integrateDwell(null, 2, 1, "R", 1);
    }

}
