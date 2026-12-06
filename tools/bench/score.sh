#!/bin/bash
# usage: score.sh  -> compiles analyzer, runs bench, prints agreement with clean-source detections
cd /home/claude/oblivian-beat; G=/opt/gradle/lib; A=app/src/main/kotlin/com/oblivian/beat/analysis
rm -rf /tmp/kout2; java -cp "$G/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp $G/kotlin-stdlib-2.0.21.jar -d /tmp/kout2 $A/Analyzer.kt $A/Fft.kt $A/NoteCleanup.kt tools/RealCheck.kt 2>&1 | grep -v "^Picked\|warning"
for f in voice_clean voice_s6 voice_s0 voice_s-6 guit_clean guit_s6 guit_s0; do java -cp "/tmp/kout2:$G/kotlin-stdlib-2.0.21.jar" RealCheckKt /tmp/bench/$f.raw >/dev/null 2>&1; done
python3 - <<'PY'
import numpy as np
def ld(n,m):
    return np.loadtxt(f'/tmp/bench/{n}.raw.{m}.csv',delimiter=',',ndmin=2)[:,0]
def sc(ref,det,tol=0.1):
    P=np.mean([np.any(np.abs(ref-d)<tol) for d in det])*100
    R=np.mean([np.any(np.abs(det-r)<tol) for r in ref])*100
    return P,R
for base,mode,names in (('voice_clean','SINGING',['voice_s6','voice_s0','voice_s-6']),('guit_clean','GUITAR',['guit_s6','guit_s0'])):
    ref=np.loadtxt(f'/tmp/bench/ref/{base}.raw.{mode}.csv',delimiter=',',ndmin=2)[:,0]
    for n in names:
        d=ld(n,mode); P,R=sc(ref,d)
        print(f'{n:10s} {mode:8s} notes {len(d):3d} (clean {len(ref):3d})  P {P:3.0f}%  R {R:3.0f}%')
    # also cross-mode leakage: other modes on the mix vs clean
PY
