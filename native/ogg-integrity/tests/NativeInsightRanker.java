package com.vrec.app.transcript;

import java.util.*;

/** Exercises the exact production JNI owner/signature on the host JVM with synthetic IDs only. */
public final class NativeInsightRanker {
    private native int rankNative(int[] offsets, int[] terms, double[] scores, int[] output);

    private static boolean similar(Set<Integer> a, Set<Integer> b) {
        if (a.isEmpty() || b.isEmpty()) return false;
        int common=0;
        for (int value:a) if(b.contains(value)) common++;
        return common*10>Math.min(a.size(), b.size())*7;
    }

    private static int[] reference(List<Set<Integer>> rows, double[] scores) {
        ArrayList<Integer> order = new ArrayList<>();
        for(int i=0;i<scores.length;i++) if(Double.isFinite(scores[i])) order.add(i);
        order.sort(Comparator.<Integer>comparingDouble(i->scores[i]).reversed().thenComparingInt(i->i));
        List<Integer> picked = new ArrayList<>();
        for (int i:order) {
            if(picked.stream().noneMatch(j->similar(rows.get(i),rows.get(j)))) picked.add(i);
            if(picked.size()==3)break;
        }
        return picked.stream().sorted().mapToInt(i->i).toArray();
    }
    private static void check(boolean condition) { if(!condition) throw new AssertionError("Native rank mismatch"); }

    public static void main(String[] args) {
        System.loadLibrary("vrec_ogg_integrity");
        NativeInsightRanker nativeRanker=new NativeInsightRanker();
        Random r=new Random(814);
        for (int iteration=0;iteration<500;iteration++) {
            int n=r.nextInt(180), total=0;
            int[] offsets=new int[n+1];double[] scores=new double[n];
            List<Set<Integer>> rows=new ArrayList<>();
            for (int i=0;i<n;i++) {
                offsets[i]=total;
                Set<Integer> row=new TreeSet<>();
                int count=r.nextInt(40);
                for(int j=0;j<count;j++)row.add(r.nextInt(100));
                rows.add(row);total+=row.size();
                scores[i]=r.nextInt(5)==0 ? Double.NEGATIVE_INFINITY : r.nextInt(20);
            }
            offsets[n]=total;int[] terms=new int[total];int used=0;
            for(Set<Integer> row:rows)for(int value:row)terms[used++]=value;
            int[] output=new int[3];
            int count=nativeRanker.rankNative(offsets,terms,scores,output);
            check(count>=0&&count<=3);
            check(Arrays.equals(reference(rows,scores),Arrays.copyOf(output,count)));
        }
        int[] output={-1,-1,-1};
        check(nativeRanker.rankNative(new int[]{0,2},new int[]{2,1},new double[]{1},output)==-1);
        check(Arrays.equals(output,new int[]{-1,-1,-1}));
        check(nativeRanker.rankNative(new int[]{0,2},new int[]{1,1},new double[]{1},output)==-1);
        check(nativeRanker.rankNative(new int[]{0,0},new int[]{},new double[]{Double.NaN},output)==-1);
        check(nativeRanker.rankNative(new int[]{0,0},new int[]{},new double[]{Double.POSITIVE_INFINITY},output)==-1);
        check(nativeRanker.rankNative(new int[]{0,0},new int[]{},new double[]{0},new int[2])==-1);
        check(nativeRanker.rankNative(new int[]{0},new int[]{},new double[]{},output)==0);
        System.out.println("NativeInsightRanker 500 JVM/JNI parity cases and malformed bounds passed");
    }
}
