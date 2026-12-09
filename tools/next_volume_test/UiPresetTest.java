package com.rita.pdftool;

import android.content.SharedPreferences;
import java.lang.reflect.*;
import java.util.*;

/** Production preset definitions plus preference-isolation regressions. */
public final class UiPresetTest {
    private static int checks;
    private static void check(boolean ok, String label) { if (!ok) throw new AssertionError(label); checks++; }
    private static double luminance(int color) {
        double total = 0; double[] weights = {.2126,.7152,.0722};
        for (int i=0;i<3;i++) { double c=((color >> (16-i*8)) & 255)/255.; total+=weights[i]*(c<=.04045?c/12.92:Math.pow((c+.055)/1.055,2.4)); }
        return total;
    }
    private static double contrast(int a,int b) { double x=luminance(a),y=luminance(b); return (Math.max(x,y)+.05)/(Math.min(x,y)+.05); }
    public static void main(String[] args) throws Exception {
        check(UiPreset.values().length==9,"nine presets: 4 paper + 5 liquid glass");
        check(UiPreset.fromId(null)==UiPreset.GROVE&&UiPreset.fromId("unknown")==UiPreset.GROVE,"safe default");
        int liquidCount = 0;
        for (UiPreset p : UiPreset.values()) if (p.isLiquidGlass()) liquidCount++;
        check(liquidCount==5,"five liquid glass variants registered");
        check(UiPreset.fromId("liquid_glass")==UiPreset.LIQUID_GLASS
                &&UiPreset.fromId("liquid_rose")==UiPreset.LIQUID_ROSE
                &&UiPreset.fromId("liquid_aurora")==UiPreset.LIQUID_AURORA
                &&UiPreset.fromId("liquid_lavender")==UiPreset.LIQUID_LAVENDER
                &&UiPreset.fromId("liquid_amber")==UiPreset.LIQUID_AMBER,"all liquid glass ids resolve");
        check(!UiPreset.GROVE.isLiquidGlass()&&!UiPreset.STUDIO.isLiquidGlass()
                &&!UiPreset.FOREST.isLiquidGlass()&&!UiPreset.MIST.isLiquidGlass(),"legacy presets untouched");
        Set<Integer> liquidDarkBgs = new HashSet<>();
        for (UiPreset p : UiPreset.values()) {
            if (p.isLiquidGlass()) {
                check(p.background(true)!=UiPreset.GROVE.background(true),"dedicated dark palette "+p);
                check(liquidDarkBgs.add(p.background(true)),"distinct liquid dark palette "+p);
            }
        }
        check(UiPreset.GROVE.background(false)==0xfff2efe3 && UiPreset.GROVE.card(false)==0xfffbf9ef,
                "default palette matches the design reference");
        Set<Integer> backgrounds=new HashSet<>();
        Set<String> ids=new HashSet<>();
        for(UiPreset p:UiPreset.values()) {
            check(ids.add(p.id)&&UiPreset.fromId(p.id)==p,"stable unique id");
            check(backgrounds.add(p.background(false)), "distinct light palette "+p);
            for(boolean dark:new boolean[]{false,true}) {
                check(contrast(p.text(dark),p.background(dark))>=4.5,"main contrast "+p+dark);
                check(contrast(p.secondary(dark),p.background(dark))>=4.5,"secondary contrast "+p+dark);
                check(contrast(p.onPrimary(dark),p.primary(dark))>=4.5,"button contrast "+p+dark);
            }
            for (String route : new String[]{"home","pdf","manga","novel","video","settings","favorites","files","library"}) {
                check(route.equals(p.normalizeRoute(route)), "preserved logical route "+route);
            }
            check("home".equals(p.normalizeRoute("bad")),"invalid route resets safely");
        }
        Map<String,Object> data=new HashMap<>();
        data.put("fav_pdf","original.pdf"); data.put("recent","original.pdf"); data.put("dark",true);
        data.put("novel_paper","SEPIA"); data.put("font_size",23f); data.put("pg2_sample","2,10,0.3");
        Map<String,Object> before=new HashMap<>(data);
        Object[] editor=new Object[1];
        editor[0]=Proxy.newProxyInstance(UiPresetTest.class.getClassLoader(),new Class[]{SharedPreferences.Editor.class},(p,m,a)->{
            if(m.getName().startsWith("put")){data.put((String)a[0],a[1]);return editor[0];}
            if(m.getName().equals("clear"))throw new AssertionError("preset cleared data");
            return m.getName().equals("commit")?true:null;
        });
        SharedPreferences sp=(SharedPreferences)Proxy.newProxyInstance(UiPresetTest.class.getClassLoader(),new Class[]{SharedPreferences.class},(p,m,a)->{
            if(m.getName().equals("edit"))return editor[0];
            if(m.getName().startsWith("get"))return data.getOrDefault(a[0],a[1]);
            return null;
        });
        Field field=Prefs.class.getDeclaredField("sp");field.setAccessible(true);field.set(null,sp);
        check("grove".equals(Prefs.getUiPreset()),"first install default");
        for(UiPreset p:UiPreset.values()) { Prefs.setUiPreset(p.id);check(p.id.equals(Prefs.getUiPreset()),"persist preset");for(String key:before.keySet())check(before.get(key).equals(data.get(key)),"preserve "+key); }
        check(data.size()==before.size()+1,"only one new appearance key");
        System.out.println("PASS UiPresetTest: "+checks+" checks");
    }
}
