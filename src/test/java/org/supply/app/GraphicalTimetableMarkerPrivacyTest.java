package org.supply.app;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import com.typesafe.config.ConfigFactory;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

public class GraphicalTimetableMarkerPrivacyTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();
    @Test public void omitsElectricalDataFromMarkersCsvButPreservesStations() throws Exception {
        Path dir=temp.getRoot().toPath();
        Files.writeString(dir.resolve("track_stations.csv"),"name,position_rwy,model_position_m\nStation A,101 0+100 N,100\n");
        var config=ConfigFactory.parseString("dcsim.grid { nodes=[{node_id=F_SECRET, position_rwy=\"101 0+200 N\"}], power_installations=[{installation_id=SECRET}] }");
        var context=new DcStudyContext(dir.resolve("run.conf"),dir,config,config.getConfig("dcsim"),"S","S","",dir,dir);
        var mapper=new BaseRoutePositionMapper(Map.of("101",0.0),Map.of("101",1000.0),Map.of(),Map.of());
        Path markers=dir.resolve("markers.csv");
        GraphicalTimetableMarkerWriter.writeGraphicalTimetableMarkers(context,mapper,dir,markers);
        String text=Files.readString(markers);
        assertTrue(text.contains("Station A"));assertFalse(text.contains("SECRET"));assertFalse(text.contains("SUPPLY_POINT"));
    }
}
