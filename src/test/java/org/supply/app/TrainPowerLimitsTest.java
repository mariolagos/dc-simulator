package org.supply.app;

import org.junit.Test;
import com.typesafe.config.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import java.nio.file.*;
import org.supply.domain.*;
import org.supply.math.Real;
import org.supply.solver.model.*;
import org.supply.solver.electrical.*;
import java.util.*;
import static org.junit.Assert.*;

public class TrainPowerLimitsTest {
    private final SystemParameters parameters=new SystemParameters(750,500,600,900,5000,200000,0,"R",-100000.0);
    private CalculationNode node(String id) {return new CalculationNode(id,id,"1","N",0,CalculationNodeType.GRID_NODE);}
    private CalculationNetwork network(double request, TrainPowerLimits limits, boolean diode, Double currentA) {
        var line=new CalculationBranch("line","line","S","T",Real.fromDouble(0.01));
        ElectricalElement source=diode?new DiodeSubstationElement("SS","S","R",Real.fromDouble(750),Real.fromDouble(0.01),true)
                :new ThyristorSubstationElement("SS","S","R",Real.fromDouble(750),Real.fromDouble(0.01),true);
        var train=new CalculationTrainLoad("T","T","R",Real.fromDouble(request),currentA,null,limits);
        return new CalculationNetwork(List.of(node("R"),node("S"),node("T")),List.of(line),List.of(train),List.of(line,source));
    }
    private DcSolver.SolveResult solve(CalculationNetwork n) {
        return DcSolver.solveWithFallback(parameters,n,Map.of("T",n.trainLoads().get(0).pReqW().asDouble()),Map.of());
    }
    private double u(DcSolver.SolveResult r) {return r.networkResult().voltages().get("T").asDouble();}
    @Test public void capsTractionAndRegenerationAndPreservesOriginalRequest() {
        for (double request : new double[]{500000,-500000,120000,-50000}) {
            var n=network(request,null,false,null);var r=solve(n);
            double expected=Math.min(200000,Math.max(-100000,request));
            assertEquals(expected,r.allocatedPowersW().get("T"),0.01);
            assertEquals(request,n.trainLoads().get(0).pReqW().asDouble(),0);
            double actual=u(r)*DcSolver.trainCurrentA(parameters,r.allocatedPowersW().get("T"),u(r));
            assertEquals(expected,actual,0.01);
            double sourceU=r.networkResult().voltages().get("S").asDouble();
            double sourceA=(750-sourceU)/0.01;
            double loss=Math.pow((sourceU-u(r))/0.01,2)*0.01;
            assertEquals(actual+loss,sourceU*sourceA,0.5);
        }
    }
    @Test public void trainOverrideMayExceedSystemDefault() {
        for (double request:new double[]{500000,-500000}) {
            var r=solve(network(request,new TrainPowerLimits(300000.0,-250000.0),false,null));
            assertEquals(request>0?300000:-250000,r.allocatedPowersW().get("T"),0.01);
        }
    }
    @Test public void currentLimitStillRestrictsActualTractionPower() {
        var r=solve(network(500000,null,false,100.0));
        double actual=u(r)*DcSolver.trainCurrentA(parameters,r.allocatedPowersW().get("T"),u(r),100.0);
        assertEquals(100,actual/u(r),1e-6);assertTrue(actual<200000);
    }
    @Test public void nonReceptiveNetworkCanRejectAllBoundedRegeneration() {
        var r=solve(network(-500000,null,true,null));
        assertEquals(0,r.allocatedPowersW().get("T"),0.01);assertEquals(900,u(r),1e-3);
    }
    @Test public void zeroPowerBoundsAndDirectSolverAreRespected() {
        for(double request:new double[]{500000,-500000}) {
            var n=network(request,new TrainPowerLimits(0.0,0.0),false,null);
            var r=solve(n);assertEquals(0,r.allocatedPowersW().get("T"),0.01);
            var direct=new SingleTimestepSolver(parameters,new LinearSystemSolver()).solve(n,"R",Map.of(),200,1e-3);
            assertTrue(direct.converged());assertEquals(750,direct.voltages().get("T").asDouble(),0.01);
        }
    }
    @Test public void fullRunReportsOriginalRequestDeviationAndAcceptedEnergy() throws Exception {
        Path dir=Files.createTempDirectory("train-power-run");
        try {
            Path workbook=dir.resolve("track.xlsx");
            try(var book=new XSSFWorkbook()) {
                var sheet=book.createSheet("AD");var h=sheet.createRow(0);
                String[] headers={"position [m]","trackSection","trackNumber","bisKm","bisMeter"};
                for(int i=0;i<headers.length;i++)h.createCell(i).setCellValue(headers[i]);
                for(int i=0;i<2;i++) {
                    var row=sheet.createRow(i+1);row.createCell(0).setCellValue(i*1000);
                    row.createCell(1).setCellValue(101);row.createCell(2).setCellValue("N");
                    row.createCell(3).setCellValue(i);row.createCell(4).setCellValue(0);
                }
                try(var out=Files.newOutputStream(workbook)){book.write(out);}
            }
            var scenario=ConfigFactory.parseResources("two-sections-order/original.conf")
                    .withoutPath("dcsim.grid.p_train_max_W")
                    .withValue("dcsim.grid.p_max_W",ConfigValueFactory.fromAnyRef(100000))
                    .withValue("dcsim.grid.p_min_W",ConfigValueFactory.fromAnyRef(-100000))
                    .withValue("dcsim.track.route_data_excel",ConfigValueFactory.fromAnyRef(workbook.toString()))
                    .withValue("dcsim.track.route_views",ConfigValueFactory.fromAnyRef(List.of(Map.of("route_id","AD","sheet","AD"))))
                    .withValue("dcsim.traffic.templates.demo",ConfigFactory.empty().root())
                    .withValue("dcsim.traffic.timetable.trains",ConfigValueFactory.fromAnyRef(List.of(
                            Map.of("id","T","template_id","demo","count",1,"p_max_W",200000,"p_min_W",-150000))))
                    .withValue("dcsim.simulationControl.tickDurationSec",ConfigValueFactory.fromAnyRef(1));
            var stations=scenario.getConfigList("dcsim.grid.power_installations").stream()
                    .map(c->c.withValue("rectifier_type",ConfigValueFactory.fromAnyRef("THYRISTOR")).root().unwrapped()).toList();
            scenario=scenario.withValue("dcsim.grid.power_installations",ConfigValueFactory.fromAnyRef(stations));
            Path exports=Files.createDirectory(dir.resolve("exports")),results=dir.resolve("results");
            Files.writeString(exports.resolve("run.csv"),"time_s,train_id,section_id,track_id,route_id,position_m,p_req_W\n"
                    +"0,T,101,N,AD,300,500000\n1,T,101,N,AD,300,-500000\n");
            var context=new DcStudyContext(dir.resolve("run.conf"),dir,scenario,scenario.getConfig("dcsim"),"power","power","",exports,results);
            DcSolver.run(context);
            Map<String,Double> values=new HashMap<>();
            for(String line:Files.readAllLines(results.resolve("power_longtable.csv"))) {
                String[] c=line.split(",",-1);
                if(c.length>=10 && c[4].equals("TRAIN") && c[5].equals("T") && !c[0].isBlank()
                        && Set.of("p_req_W","p_W","p_dev_W","e_consumed_J","e_regenerated_J").contains(c[6]))
                    values.put(c[0]+":"+c[6],Double.parseDouble(c[7]));
            }
            assertEquals(500000,values.get("0.0:p_req_W"),0);
            assertEquals(200000,values.get("0.0:p_W"),0.5);
            assertEquals(300000,values.get("0.0:p_dev_W"),0.5);
            assertEquals(-500000,values.get("1.0:p_req_W"),0);
            assertEquals(-150000,values.get("1.0:p_W"),0.5);
            assertEquals(-350000,values.get("1.0:p_dev_W"),0.5);
            assertEquals(200000,values.get("1.0:e_consumed_J"),0.5);
            assertEquals(150000,values.get("1.0:e_regenerated_J"),0.5);
        } finally {
            try(var paths=Files.walk(dir)) {
                for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);
            }
        }
    }

}
