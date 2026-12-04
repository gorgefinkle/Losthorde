package dev.deadstreets.core;

import java.util.UUID;

/** Pure lifecycle and sound unit probes, no server required. */
public final class HordeStateHarness {
    private static int checks;
    private static void check(boolean yes) {checks++;if(!yes)throw new AssertionError("Failed horde probe #"+checks);}
    private static void check(boolean yes, String message) {
        checks++;
        if(!yes)throw new AssertionError("Failed horde probe #"+checks+": "+message);
    }
    public static void main(String[] args) {
        UUID id=UUID.randomUUID(),world=UUID.randomUUID();
        HordeState docile=new HordeState(id,world,20,Temperament.DOCILE,0,0,0,1_000L);
        check(!docile.hear(30,0,1,2_000L));
        check(docile.hear(24,0,1,2_000L));
        check(!docile.hear(75,0,2.5,2_000L));
        check(Math.abs(docile.waypointX()-docile.x())<0.0001
                && Math.abs(docile.waypointZ()-docile.z())<0.0001,"new horde waypoint starts at the shared horde position");
        docile.advance(3_000L,1.0);
        check(docile.x()>0 && docile.x()<=2);
        docile.advanceWaypoint(3_000L,1.0);
        check(Math.abs(docile.waypointX()-docile.x())<0.0001
                && Math.abs(docile.waypointZ()-docile.z())<0.0001,"virtual lead follows migration while the population is virtual");
        docile.advanceWaypoint(4_000L,2.0);
        check(docile.waypointX()>0.0,"virtual waypoint advances with the horde heading without a mob");
        check(docile.isApproaching(100,0,4_000L),"horde heading toward viewer is an approaching horde");
        check(!docile.isApproaching(-100,0,4_000L),"horde heading away from viewer is not tracked");
        check(!docile.isApproaching(0,100,4_000L),"sideways-moving horde is not treated as approaching");
        check(!docile.isApproaching(Double.NaN,0,4_000L),"invalid viewer coordinate is rejected");
        String saved=docile.save();
        HordeState restored=HordeState.restore(saved);
        check(Math.abs(restored.waypointX()-docile.waypointX())<0.0001
                && Math.abs(restored.waypointZ()-docile.waypointZ())<0.0001,"virtual waypoint position persists across restart");
        check(restored.id().equals(docile.id()));
        check(restored.worldId().equals(world));
        check(restored.population()==20 && restored.pending()==20);
        check(restored.temperament()==Temperament.DOCILE);
        String[] currentFields=saved.split("\\|",-1);
        String legacyR35=String.join("|",java.util.Arrays.copyOf(currentFields,12))+"|"+UUID.randomUUID();
        HordeState fromR35=HordeState.restore(legacyR35);
        check(Math.abs(fromR35.waypointX()-fromR35.x())<0.0001,"R35 entity-waypoint save restores to its horde anchor");
        String legacyR33=String.join("|",java.util.Arrays.copyOf(currentFields,12));
        HordeState fromR33=HordeState.restore(legacyR33);
        check(Math.abs(fromR33.waypointZ()-fromR33.z())<0.0001,"R33 state restores to its horde anchor");
        double pos=restored.x();
        restored.advance(10_000_000L,0.75);
        check(restored.x()-pos<3.76); // downtime is capped to five simulated seconds
        restored.materialized();restored.materialized();
        check(restored.pending()==18 && restored.population()==20);
        double anchor=restored.x();
        restored.advance(10_005_000L,1.0);
        check(restored.x()>anchor); // the remaining virtual population continues migrating
        check(HordeState.restore(restored.save()).pending()==18);
        double waypointBeforeFullyMaterialized=restored.waypointX();
        while(restored.pending()>0) restored.materialized();
        restored.advanceWaypoint(10_006_000L,1.0);
        check(restored.waypointX()>waypointBeforeFullyMaterialized,
                "group locator keeps moving after all zombies are materialized");
        restored.died();
        check(restored.population()==19);
        restored.died();
        check(restored.population()==18 && restored.pending()==0);
        double waypointAfterDeaths=restored.waypointX();
        restored.advanceWaypoint(10_011_000L,1.0);
        check(restored.waypointX()>waypointAfterDeaths,
                "group locator remains active while physical horde members survive");
        HordeState frenzied=new HordeState(UUID.randomUUID(),world,5,Temperament.FRENZIED,0,0,0,0);
        check(frenzied.hear(125,0,1,1));
        check(!frenzied.hear(130,0,1,1));
        check(frenzied.hear(300,0,3,1));
        check(!frenzied.hear(Double.NaN,0,2,1));
        for(int n=0;n<5;n++) {frenzied.materialized();frenzied.died();}
        check(frenzied.pending()==0 && frenzied.empty());
        boolean rejected=false;
        try {frenzied.materialized();} catch(IllegalStateException ex){rejected=true;}
        check(rejected);
        for(String bad:new String[]{"","a|b","x|y|10|11|FRENZIED|0|0|0|0|||0"}) {
            rejected=false;try{HordeState.restore(bad);}catch(RuntimeException ex){rejected=true;}
            check(rejected);
        }
        System.out.println("HordeStateHarness: "+checks+" checks passed");
    }
}
