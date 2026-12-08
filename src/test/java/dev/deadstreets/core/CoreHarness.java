package dev.deadstreets.core;

import java.util.SplittableRandom;

/** Run with: javac -d build/core src/main/java/dev/deadstreets/core/*.java src/test/java/dev/deadstreets/core/*.java
 * then: java -ea -cp build/core dev.deadstreets.core.CoreHarness
 */
public final class CoreHarness {
    private static int assertions=0;
    private static void check(boolean yes, String what) { if(!yes) throw new AssertionError(what); assertions++; }
    public static void main(String[] args) {
        var rules = new SpawnerCycle.Rules(2,5,30,60,16,60_000);
        var rnd = new SplittableRandom(1234);
        var c = new SpawnerCycle();
        var first = c.tick(1_000L,true,0,rules,rnd);
        check(first.firstWave() && first.spawnCount() >= 2 && first.spawnCount() <=5,"instant wave");
        long firstDelay = first.remainingSeconds();
        check(firstDelay>=30 && firstDelay<=60,"random interval");
        check(c.tick(2_000,true,4,rules,rnd).spawnCount()==0,"no repeat for player two");
        check(c.tick(5_000,false,4,rules,rnd).active()==false,"deactivation");
        check(c.tick(6_000,true,4,rules,rnd).spawnCount()==0,"no boundary reactivation abuse");
        check(c.tick(90_000,false,0,rules,rnd).spawnCount()==0,"inactive no spawn");
        check(c.tick(150_000,true,0,rules,rnd).firstWave(),"rearm after cooldown");
        c.tick(151_000,false,0,rules,rnd);
        var restored=SpawnerCycle.restore(c.save(151_000));
        check(restored.tick(152_000,true,0,rules,rnd).spawnCount()==0,"restart no instant duplication");
        var capped=new SpawnerCycle();
        check(capped.tick(1,true,16,rules,rnd).capped(),"max-nearby cap");
        check(capped.tick(2,true,12,rules,rnd).spawnCount()<=4,"cap after resume");
        check(DangerRating.calculate(200,Temperament.DOCILE).level()==DangerRating.Level.HIGH,"large docile horde still dangerous");
        check(DangerRating.calculate(5,Temperament.FRENZIED).level()==DangerRating.Level.LOW,"small frenzied horde not extreme");
        check(DangerRating.calculate(85,Temperament.AGITATED).level()==DangerRating.Level.HIGH,"mixed danger");
        for(var t:Temperament.values()) check(t.baseHearingRange()>0 && t.dangerMultiplier()>0,"temperament config");
        var range = new PopulationRoller.Range(2,10);
        int rolled=PopulationRoller.roll(54321L,"city7-district5-build8","RESIDENTIAL",range);
        check(rolled>=2 && rolled<=10,"range bound");
        check(rolled==PopulationRoller.roll(54321L,"city7-district5-build8","RESIDENTIAL",range),"deterministic per-build roll");
        var player=java.util.UUID.randomUUID();var horde=java.util.UUID.randomUUID();
        var gate=new HordeAlertGate(150,180_000L);
        check(!gate.observe(player,horde,175,1000),"outside alert range");
        check(gate.observe(player,horde,145,2000),"genuinely approaching horde");
        check(!gate.observe(player,horde,110,3000),"no repeated alert");
        check(!gate.observe(player,horde,145,4000),"receding group no alert");
        // Boundary-crossing builds must distribute each ordinal exactly once, even with negative chunks.
        var multi = new MetropolisFlag("world-a", 431L, "build-001", "RESIDENTIAL", -19, 50, -18, 25, 76, 35);
        var generous = new PopulationRoller.Range(64,64);
        var visited = new java.util.HashSet<Integer>();
        int total = 0;
        for (int cx=-2;cx<=1;cx++) for(int cz=-2;cz<=2;cz++) {
            var assigned=PopulationPlan.inChunk(multi,generous,cx,cz,256);
            for(var cnd:assigned) {
                check(cnd.chunkX()==cx && cnd.chunkZ()==cz, "chunk ownership");
                check(cnd.x() >= multi.minX() && cnd.x()<=multi.maxX() && cnd.z()>=multi.minZ() && cnd.z()<=multi.maxZ(),"footprint placement");
                check(visited.add(cnd.index()),"no ordinal duplicated across chunks");
                total++;
            }
            check(assigned.equals(PopulationPlan.inChunk(multi,generous,cx,cz,256)),"repeatable chunk assignment");
        }
        check(total==64 && visited.size()==64,"all 64 walkers assigned once");
        check(PopulationPlan.inChunk(multi,new PopulationRoller.Range(0,0),-1,-1,256).isEmpty(),"empty flag cannot generate zombies");
        check(PopulationPlan.activationKey(multi).equals(PopulationPlan.activationKey(multi)),"persistent marker key stable");
        try {PopulationPlan.inChunk(multi,generous,0,0,10);throw new AssertionError("missing limit");}
        catch(IllegalArgumentException expected){assertions++;}
        var infectionChances = new InfectionRules.Chances(1.0,1.5,2.5,3.5,5.0);
        check(InfectionRules.chancePercent(InfectionRules.Profile.ORDINARY,infectionChances)==1.0,"ordinary infection stays rare");
        check(InfectionRules.chancePercent(InfectionRules.Profile.MANAGED,infectionChances)>infectionChances.ordinary(),"managed walkers are riskier");
        check(InfectionRules.chancePercent(InfectionRules.Profile.DROWNED,infectionChances)>infectionChances.managed(),"drowned are riskier than managed walkers");
        check(InfectionRules.chancePercent(InfectionRules.Profile.HUSK,infectionChances)>infectionChances.drowned(),"husks are riskier than drowned");
        check(InfectionRules.chancePercent(InfectionRules.Profile.HORDE,infectionChances)>infectionChances.husk(),"horde walkers are riskier than husks");
        check(!InfectionRules.rollSucceeds(1.0,1.0),"chance boundary does not infect");
        check(InfectionRules.rollSucceeds(1.0,0.999),"roll below chance infects");
        check(!InfectionRules.rollSucceeds(0.0,0.0),"zero chance never infects");
        check(InfectionRules.rollSucceeds(100.0,99.999),"100 percent chance always infects");
        try { new InfectionRules.Chances(101,1,1,1,1); throw new AssertionError("infection chance validation"); }
        catch(IllegalArgumentException expected) { assertions++; }
        try { InfectionRules.rollSucceeds(1.0,100.0); throw new AssertionError("infection roll validation"); }
        catch(IllegalArgumentException expected) { assertions++; }
        check(!PopperRules.spawnSucceeds(2.0,2.0),"Popper chance boundary does not spawn");
        check(PopperRules.spawnSucceeds(2.0,1.999),"Popper roll below chance spawns");
        check(!PopperRules.spawnSucceeds(0.0,0.0),"zero Popper chance never spawns");
        check(PopperRules.spawnSucceeds(100.0,99.999),"100 percent Popper chance always spawns");
        for(int spiders=0;spiders<=4;spiders++)
            check(PopperRules.spiderCount(0,4,spiders)==spiders,"Popper offspring permits exactly 0-4 spiders");
        check(PopperRules.spiderCount(2,4,0)==2 && PopperRules.spiderCount(2,4,2)==4,
                "configured small-spider bounds respected");
        try { PopperRules.spiderCount(-1,4,0); throw new AssertionError("negative spider bound"); }
        catch(IllegalArgumentException expected) { assertions++; }
        try { PopperRules.spiderCount(0,5,0); throw new AssertionError("spider cap"); }
        catch(IllegalArgumentException expected) { assertions++; }

        var playerZombieChances = PlayerZombieRules.Chances.DEFAULT;
        check(PlayerZombieRules.choose(playerZombieChances, 0.0) == PlayerZombieRules.Variant.CRAWLER,
                "player zombie first subtype boundary");
        check(playerZombieChances.crawler() > playerZombieChances.hulk()
                        && playerZombieChances.crawler() > playerZombieChances.popper()
                        && playerZombieChances.crawler() > 100.0 - playerZombieChances.crawler()
                                - playerZombieChances.hulk() - playerZombieChances.popper(),
                "crawler is the most likely player-zombie outcome, including vanilla");
        check(PlayerZombieRules.choose(playerZombieChances, 44.999) == PlayerZombieRules.Variant.CRAWLER,
                "crawler 45 percent weight");
        check(PlayerZombieRules.choose(playerZombieChances, 45.0) == PlayerZombieRules.Variant.HULK,
                "hulk boundary after crawler");
        check(PlayerZombieRules.choose(playerZombieChances, 50.0) == PlayerZombieRules.Variant.POPPER,
                "popper boundary after hulk");
        check(PlayerZombieRules.choose(playerZombieChances, 65.0) == PlayerZombieRules.Variant.NORMAL,
                "remaining 35 percent selects normal player zombie");
        check(PlayerZombieRules.choose(playerZombieChances, 99.999) == PlayerZombieRules.Variant.NORMAL,
                "normal player zombie upper range");
        check(PlayerZombieRules.choose(new PlayerZombieRules.Chances(0,0,100), 99.999)
                == PlayerZombieRules.Variant.POPPER, "100 percent special subtype");
        check(PlayerZombieRules.Variant.parse("crawler") == PlayerZombieRules.Variant.CRAWLER,
                "variant persistence parser");
        try { new PlayerZombieRules.Chances(60,30,20); throw new AssertionError("variant probability overflow"); }
        catch (IllegalArgumentException expected) { assertions++; }
        try { PlayerZombieRules.choose(playerZombieChances, 100.0); throw new AssertionError("variant roll range"); }
        catch (IllegalArgumentException expected) { assertions++; }
        System.out.println("PASS " + assertions + " Dead Streets R15 core assertions, JDK " + Runtime.version());
    }
}
