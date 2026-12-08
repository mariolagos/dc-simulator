package org.supply.report;

import org.apache.poi.ss.usermodel.*;
import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Experimental WE analysis; reads installation worksheets from results_installation.xlsx.
 * Sample at t_i represents [t_i,t_{i+1}); final sample ends at analysisEnd_s.
 * No resampling or constant-dt assumption. Power is W, current A, time s.
 */
public final class PeriodicityAnalysis {
    private record Sample(double t, double p, double i) {}
    private record Segment(double from, double to, double p, double i) {}
    private record Stats(double energyKWh, double meanKW, double rmsA) {}

    public static void main(String[] args) throws Exception {
        if (args.length != 5) {
            throw new IllegalArgumentException("Usage: WePeriodicityAnalysis input.xlsx outputDir start_s end_s headway_s");
        }
        Path input = Path.of(args[0]), dir = Path.of(args[1]);
        double start = Double.parseDouble(args[2]), end = Double.parseDouble(args[3]);
        double period = Double.parseDouble(args[4]);
        if (!(end > start && period > 0)) throw new IllegalArgumentException("Invalid analysis interval or period");
        Files.createDirectories(dir);
        Map<String, List<Segment>> series = new LinkedHashMap<>();
        try (Workbook wb = WorkbookFactory.create(input.toFile())) {
            for (Sheet sheet : wb) {
                if (sheet.getSheetName().equalsIgnoreCase("Metadata")) continue;
                Row header = sheet.getRow(0);
                if (header == null) continue;
                Map<String,Integer> cols = new HashMap<>();
                for (Cell c : header) {
                    if (c.getCellType() == CellType.STRING) {
                        String name = c.getStringCellValue();
                        int dot = name.lastIndexOf('.');
                        if (dot >= 0) cols.put(name.substring(dot + 1), c.getColumnIndex());
                    }
                }
                if (!cols.keySet().containsAll(List.of("time_s", "p_W", "i_A"))) continue;
                List<Sample> samples = new ArrayList<>();
                for (int r=1; r<=sheet.getLastRowNum(); r++) {
                    Row row = sheet.getRow(r);
                    if (row == null) continue;
                    Cell tc = row.getCell(cols.get("time_s"));
                    if (tc == null || tc.getCellType() != CellType.NUMERIC) continue;
                    samples.add(new Sample(value(row,cols,"time_s"),value(row,cols,"p_W"),value(row,cols,"i_A")));
                }
                if (samples.size() < 2) throw new IllegalArgumentException("Insufficient samples: " + sheet.getSheetName());
                List<Segment> segments = new ArrayList<>();
                for (int k=0; k<samples.size(); k++) {
                    if (k == samples.size() - 1 && samples.get(k).t == end) {
                        break;
                    }
                    Sample s = samples.get(k);
                    double next = k+1 < samples.size() ? samples.get(k+1).t : end;
                    if (!(next > s.t)) throw new IllegalArgumentException("Non-increasing time in " + sheet.getSheetName());
                    double a = Math.max(start,s.t), b = Math.min(end,next);
                    if (b>a) segments.add(new Segment(a,b,s.p,s.i));
                }
                requireCoverage(segments,start,end,sheet.getSheetName());
                series.put(sheet.getSheetName(),segments);
            }
        }
        if (series.isEmpty()) throw new IllegalArgumentException("No installation series found");
        // Sum instantaneous power on a shared boundary grid; this does not require identical sampling.
        SortedSet<Double> boundaries = new TreeSet<>(List.of(start,end));
        for (List<Segment> segments : series.values()) for (Segment s:segments) {
            boundaries.add(s.from); boundaries.add(s.to);
        }
        List<Segment> total = new ArrayList<>();
        List<Double> times = new ArrayList<>(boundaries);
        for (int j=0; j+1<times.size(); j++) {
            double a=times.get(j), b=times.get(j+1), p=0;
            for (List<Segment> segments:series.values()) p+=at(segments,a).p;
            total.add(new Segment(a,b,p,Double.NaN));
        }
        series.put("TOTAL",total);

        try (BufferedWriter out=Files.newBufferedWriter(dir.resolve("autocorrelation.csv"))) {
            out.write("series,lag_s,correlation,overlap_s\n");
            double lagStep = 60.0; // exploratory lag grid; adjust for finer peak detection
            for (var entry:series.entrySet()) {
                List<Segment> s=entry.getValue();
                for (double lag=0; lag<=Math.min(2*period,end-start-lagStep)+1e-9;lag+=lagStep) {
                    double corr=correlation(s,lag,start,end);
                    out.write(String.format(Locale.ROOT,"%s,%.3f,%.9f,%.3f%n",entry.getKey(),lag,corr,end-start-lag));
                }
            }
        }
        try (BufferedWriter out=Files.newBufferedWriter(dir.resolve("cycles.csv"))) {
            out.write("series,cycle,start_s,end_s,energy_kWh,p_mean_kW,i_rms_A\n");
            for (var entry:series.entrySet()) {
                for (int cycle=0; start+(cycle+1)*period<=end+1e-9;cycle++) {
                    double a=start+cycle*period, b=a+period;
                    Stats v=stats(entry.getValue(),a,b);
                    out.write(String.format(Locale.ROOT,"%s,%d,%.3f,%.3f,%.9f,%.9f,%.9f%n",
                            entry.getKey(),cycle+1,a,b,v.energyKWh,v.meanKW,v.rmsA));
                }
            }
        }
        System.out.println("Created autocorrelation.csv and cycles.csv in " + dir);
    }

    private static double value(Row row, Map<String,Integer> cols, String key) {
        Cell c=row.getCell(cols.get(key));
        if (c==null || c.getCellType()!=CellType.NUMERIC) throw new IllegalArgumentException("Non-numeric " + key + " at row " + (row.getRowNum()+1));
        return c.getNumericCellValue();
    }
    private static void requireCoverage(List<Segment> s,double start,double end,String name) {
        if (s.isEmpty() || Math.abs(s.get(0).from-start)>1e-7 || Math.abs(s.get(s.size()-1).to-end)>1e-7)
            throw new IllegalArgumentException("Series does not cover analysis window: " + name);
        for (int i=1;i<s.size();i++) if (Math.abs(s.get(i-1).to-s.get(i).from)>1e-7)
            throw new IllegalArgumentException("Gap in " + name);
    }
    private static Segment at(List<Segment> s,double t) {
        int lo=0,hi=s.size()-1;
        while(lo<=hi) { int mid=(lo+hi)>>>1; Segment v=s.get(mid);
            if(t<v.from) hi=mid-1; else if(t>=v.to) lo=mid+1; else return v;
        }
        throw new IllegalArgumentException("Missing sample at t="+t);
    }
    private static Stats stats(List<Segment> s,double a,double b) {
        double sumP=0,sumI2=0;
        for(Segment v:s) { double dt=Math.max(0,Math.min(b,v.to)-Math.max(a,v.from));
            sumP+=v.p*dt; if(!Double.isNaN(v.i))sumI2+=v.i*v.i*dt;
        }
        return new Stats(sumP/3_600_000.0,sumP/(b-a)/1000.0,
                Double.isNaN(s.get(0).i)?Double.NaN:Math.sqrt(sumI2/(b-a)));
    }
    /** Pearson correlation of the two overlapping, shifted, piecewise-constant series.
     * Separate means and variances are computed on the overlap, preventing mean-level bias.
     */
    private static double correlation(List<Segment> s,double lag,double start,double end) {
        double a=start,b=end-lag;
        double sx=0,sy=0,sxx=0,syy=0,sxy=0,weight=0;
        int i=0,j=0;
        while(i<s.size() && s.get(i).to<=a)i++;
        while(j<s.size() && s.get(j).to<=a+lag)j++;
        double t=a;
        while(t<b-1e-9) {
            Segment x=s.get(i),y=s.get(j);
            double next=Math.min(b,Math.min(x.to,y.to-lag)),dt=next-t;
            if(dt<=0)throw new IllegalStateException("Non-progressing correlation sweep");
            sx+=x.p*dt; sy+=y.p*dt; sxx+=x.p*x.p*dt; syy+=y.p*y.p*dt;
            sxy+=x.p*y.p*dt; weight+=dt; t=next;
            if(t>=x.to-1e-9)i++;
            if(t+lag>=y.to-1e-9)j++;
        }
        double vx=sxx-sx*sx/weight,vy=syy-sy*sy/weight;
        return vx>0 && vy>0 ? (sxy-sx*sy/weight)/Math.sqrt(vx*vy) : Double.NaN;
    }
}
