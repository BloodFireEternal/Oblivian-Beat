import numpy as np, subprocess, sys, os
sr=44100
G='/opt/gradle/lib'
def load(n): return np.fromfile(f'/tmp/real/{n}.raw',dtype='<i2').reshape(-1,2).astype(np.float32)/32768
def rms(x): return np.sqrt(np.mean(x**2))+1e-9
voice=np.concatenate([load('v10'),load('v14')])           # mono voice duplicated to stereo
guit=load('flam')
bg=load('demucs')
N=min(len(voice),len(bg))
def mk(name,sig,bgsig,snr_db):
    n=min(len(sig),len(bgsig)); s=sig[:n]; b=bgsig[:n]
    b=b*(rms(s)/rms(b))*10**(-snr_db/20)
    m=s+b; m/=max(1,np.abs(m).max())*1.05
    (m*32767).astype('<i2').tofile(f'/tmp/bench/{name}.raw')
for snr in (6,0,-6): mk(f'voice_s{snr}',voice,bg,snr)
for snr in (6,0): mk(f'guit_s{snr}',guit,bg,snr)
mk('voice_clean',voice,bg*0,0); mk('guit_clean',guit,bg*0,0)
