package org.supply.app;

import com.typesafe.config.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.supply.domain.RunSample;
import org.supply.track.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

public class DcCheckModesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private Path root;
    private Config traffic;

    @Before public void fixture() throws Exception {
        root=temp.getRoot().toPath();
        try(var book=new XSSFWorkbook()) {
            var sheet=book.createSheet("track");var h=sheet.createRow(0);
            String[] headers={"position [m]","trackSection","trackNumber","bisKm","bisMeter"};
            for(int i=0;i<headers.length;i++)h.createCell(i).setCellValue(headers[i]);
            for(int i=0;i<2;i++) {
                var row=sheet.createRow(i+1);row.createCell(0).setCellValue(i*1000);
                row.createCell(1).setCellValue(1);row.createCell(2).setCellValue("N");
                row.createCell(3).setCellValue(i);row.createCell(4).setCellValue(0);
            }
            var run=book.createSheet("run");var rh=run.createRow(0);
            String[] cols={"time [s]","position [m]","primaryMotoringPower [kW]","primaryMotorBrakingPower [kW]"};
            for(int i=0;i<cols.length;i++)rh.createCell(i).setCellValue(cols[i]);
            for(int i=0;i<3;i++) {
                var row=run.createRow(i+1);row.createCell(0).setCellValue(i);
                row.createCell(1).setCellValue(i*100);row.createCell(2).setCellValue(100);row.createCell(3).setCellValue(0);
            }
            try(var out=Files.newOutputStream(root.resolve("track.xlsx"))){book.write(out);}
        }
        traffic=ConfigFactory.parseString("""
            study {id=demo, name=Demo}
            report.graphical-timetable {enabled=true,base-route {id=TEST,sections=["1"]}}
            dcsim {
              track {route_data_excel="track.xlsx",route_views=[{route_id=TEST,sheet=track}]}
              simulationControl {simulationStart="00:00:00",simulationEnd="00:00:03",tickDurationSec=1}
              traffic {
                timetable.trains=[{id=T,template_id=demo,routeId=TEST,sectionId="1",trackId=N,count=1,departure="00:00:00"}]
                templates.demo {run_excel="track.xlsx",run_excel_sheet=run}
              }
            }
            """);
    }
    private Config grid() {
        return ConfigFactory.parseString("""
            dcsim.grid {
              u_nominal_V=750,u_min_V=500,u_cutoff_V=600,u_max_V=900,i_train_max_A=5000,p_train_max_W=10000000,p_allow_W=0,reference_node_id=R0
              nodes=[{node_id=F0,position_rwy="1 0+000 N"},{node_id=F1,position_rwy="1 1+000 N"},
                     {node_id=R0,position_rwy="1 0+000 N"},{node_id=R1,position_rwy="1 1+000 N"}]
              lines=[{line_id=F,node_from_id=F0,node_to_id=F1,resistance_ohm_per_m=0.0001},
                     {line_id=R,node_from_id=R0,node_to_id=R1,resistance_ohm_per_m=0.0001}]
              power_installations=[{installation_id=SS,installation_category=SUBSTATION,rectifier_type=DIODE,emf_V=750,internal_resistance_ohm=0.01,enabled=true}]
              installation_connections=[{installation_id=SS,connection_type=FEEDING,node_id=F0},{installation_id=SS,connection_type=RETURN,node_id=R0}]
            }
            dcsim.traffic.routes.TEST {feeding_lines=[F],return_lines=[R]}
            """);
    }
    private DcStudyContext context(Config c) {
        return new DcStudyContext(root.resolve("run.conf"),root,c,c.getConfig("dcsim"),"demo","Demo","",
                root.resolve("dc/demo/exports"),root.resolve("dc/demo/results"));
    }
    private void assertUntouched() {
        assertFalse(Files.exists(root.resolve("dc/demo/exports")));
        assertFalse(Files.exists(root.resolve("dc/demo/results")));
    }
    @Test public void trafficOnlyCreatesRealTimetableWithoutGrid() throws Exception {
        var c=traffic.withValue("check.mode",ConfigValueFactory.fromAnyRef("traffic-only"));
        var result=DcCheck.run(context(c),null);
        assertTrue(result.report(),result.valid());
        assertTrue(result.report().contains("PASS Traffic samples"));
        assertTrue(result.report().contains("PASS Planned graphical timetable"));
        assertFalse(result.report().contains("PASS Calculation network"));
        var lines=Files.readAllLines(root.resolve("dc/demo/checks/demo_graphical_timetable.csv"));
        assertTrue(lines.toString(),lines.stream().anyMatch(x->x.contains(",T,100.0,")));
        assertTrue(result.reportPath().getFileName().toString().contains("_traffic_input_check"));
        assertUntouched();
    }
    @Test public void trafficOnlyIgnoresSuppliedMalformedElectricalInput() throws Exception {
        var c=grid().withFallback(traffic)
                .withValue("dcsim.grid",ConfigValueFactory.fromAnyRef("not a grid"));
        var result=DcCheck.run(context(c),null,DcCheck.Mode.TRAFFIC_ONLY);
        assertTrue(result.report(),result.valid());assertUntouched();
    }
    @Test public void gridOnlyAcceptsNoTrafficObject() throws Exception {
        var c=grid().withFallback(traffic).withoutPath("dcsim.traffic");
        var result=DcCheck.run(context(c),null,DcCheck.Mode.GRID_ONLY);
        assertTrue(result.report(),result.valid());
        assertTrue(result.report().contains("PASS Calculation network"));
        assertFalse(result.report().contains("RunExcel traffic export"));
        assertFalse(Files.exists(root.resolve("dc/demo/checks/demo_graphical_timetable.csv")));
        assertUntouched();
    }
    @Test public void gridOnlyDoesNotReadMissingTrafficProfile() throws Exception {
        var c=grid().withFallback(traffic).withValue("dcsim.traffic.templates.demo.run_excel",ConfigValueFactory.fromAnyRef("absent.xlsx"));
        var result=DcCheck.run(context(c),null,DcCheck.Mode.GRID_ONLY);
        assertTrue(result.report(),result.valid());assertUntouched();
    }
    @Test public void defaultStillRequiresBothParts() throws Exception {
        var noGrid=DcCheck.run(context(traffic),null);
        assertFalse(noGrid.valid());assertTrue(noGrid.report().contains("Grid and installation input"));
        var noTraffic=DcCheck.run(context(grid().withFallback(traffic).withoutPath("dcsim.traffic")),null);
        assertFalse(noTraffic.valid());assertTrue(noTraffic.report().contains("RunExcel traffic export"));
    }
    @Test public void fullCheckStillChecksElectricalPlacement() throws Exception {
        var result=DcCheck.run(context(grid().withFallback(traffic)),null);
        assertTrue(result.report(),result.valid());
        assertTrue(result.report().contains("PASS Train placement"));
        assertTrue(result.reportPath().endsWith("demo_input_check.txt"));assertUntouched();
    }
    @Test public void unknownPhysicalRouteFailsWithoutGrid() throws Exception {
        var c=ConfigFactory.parseString("dcsim.traffic.timetable.trains=[{id=T,template_id=demo,routeId=UNKNOWN,count=1,departure=\"00:00:00\"}]").withFallback(traffic);
        var result=DcCheck.run(context(c),null,DcCheck.Mode.TRAFFIC_ONLY);
        assertFalse(result.valid());assertTrue(result.report().contains("Unknown track route"));
    }
    @Test public void trafficOnlyStillValidatesProfileInputs() throws Exception {
        var c=traffic.withValue("dcsim.traffic.templates.demo.run_excel",ConfigValueFactory.fromAnyRef("absent.xlsx"));
        var result=DcCheck.run(context(c),null,DcCheck.Mode.TRAFFIC_ONLY);
        assertFalse(result.valid());assertTrue(result.report().contains("Run source not found"));
    }
    @Test public void rawTrafficChecksSurviveUnavailableElectricalNetwork() {
        var errors=new ArrayList<String>();var detail=new StringBuilder();
        TrafficInputCheck.inspect(List.of(new RunSample(0,"T","1","N","TEST",0,100),
                new RunSample(0,"T","1","N","TEST",1,100),
                new RunSample(1,"U","1","N","TEST",Double.NaN,100),
                new RunSample(Double.NaN,"V","1","N","TEST",0,100)),null,errors,detail);
        assertEquals(errors.toString(),3,errors.size());assertTrue(errors.stream().anyMatch(x->x.contains("Duplicate train")));
    }
    @Test public void gridOnlyStillRejectsInvalidReferenceNode() throws Exception {
        var c=grid().withFallback(traffic).withoutPath("dcsim.traffic")
                .withValue("dcsim.grid.reference_node_id",ConfigValueFactory.fromAnyRef("MISSING"));
        var result=DcCheck.run(context(c),null,DcCheck.Mode.GRID_ONLY);
        assertFalse(result.valid());assertTrue(result.report().contains("Unknown system reference node"));
    }
    @Test public void mutuallyExclusiveFlagsAndInvalidModesFailClearly() {
        assertThrows(IllegalArgumentException.class,()->DcCheck.main(new String[]{"--traffic-only","--grid-only","none.conf"}));
        assertThrows(IllegalArgumentException.class,()->DcCheck.run(context(traffic.withValue("check.mode",ConfigValueFactory.fromAnyRef("typo"))),null));
    }
}
