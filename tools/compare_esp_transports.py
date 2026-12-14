"""Bounded HTTP/MQTT comparison on one ESP; always restore original MQTT settings."""
import argparse
import json
import time
from pathlib import Path
import serial
from watch_esp_serial import timestamp, write_status


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--port',default='COM5')
    p.add_argument('--device',required=True)
    p.add_argument('--host',required=True)
    p.add_argument('--password-file',required=True,type=Path)
    p.add_argument('--output',required=True,type=Path)
    p.add_argument('--http-seconds',type=int,default=600)
    p.add_argument('--mqtt-seconds',type=int,default=300)
    a=p.parse_args()
    if not 30<=a.http_seconds<=600 or not 30<=a.mqtt_seconds<=600:p.error('Each phase must be 30..600 seconds')
    if (a.output/'status.json').exists():p.error('Choose a new output directory')
    password=a.password_file.read_text(encoding='utf-8-sig').strip()
    if not 16<=len(password.encode())<80:p.error('Invalid local credential length')
    a.output.mkdir(parents=True,exist_ok=True)
    state=dict(state='STARTING',startedAt=timestamp(),phase='BASELINE',originalTransport='MQTT',
               restoredOriginal=False,httpSeconds=a.http_seconds,mqttSeconds=a.mqtt_seconds,
               scope='Same application/SSID; HTTP-only removes MQTT SDK activity. HTTP normal timeout differs from fallback; not a matched timeout experiment.')
    connection=serial.Serial(port=None,baudrate=115200,timeout=.2,write_timeout=2)
    connection.dtr=False;connection.rts=False;connection.port=a.port
    buffer=bytearray();next_status=0;identity=False;selected=None;saved=0;errors=0
    changed=False;restored=False;replay=False
    with (a.output/'serial.jsonl').open('a',encoding='utf-8',buffering=1) as records, (a.output/'serial.log').open('a',encoding='utf-8',buffering=1) as readable:
        def record(text,category='serial'):
            text=text.replace(password,'[REDACTED]')
            at=timestamp();r=dict(at=at,category=category,text=text,phase=state['phase'])
            records.write(json.dumps(r,ensure_ascii=False)+'\n');readable.write(f'{at} [{category}] {text}\n')
        def pump(allow_stop=True):
            nonlocal buffer,next_status,identity,selected,saved,errors,replay
            if allow_stop and (a.output/'STOP').exists():raise RuntimeError('STOP requested')
            if time.monotonic()>=next_status:
                state['updatedAt']=timestamp();write_status(a.output,state);next_status=time.monotonic()+2
            buffer.extend(connection.read(max(1,min(connection.in_waiting,4096))))
            while b'\n' in buffer:
                raw,_,rest=buffer.partition(b'\n');buffer=bytearray(rest)
                text=raw.decode(errors='replace').rstrip('\r')
                if not text:continue
                record(text)
                if text.startswith('LOG_BEGIN'):replay=True
                elif text=='LOG_END' or text.startswith(('rst:','ets ')):replay=False
                if replay:continue
                if text.startswith('Cloud API:'):
                    if f'Device: {a.device} |' not in text:raise RuntimeError('Device identity changed')
                    identity=True
                if text.startswith('Transport: '):selected=text.split(' |')[0].removeprefix('Transport: ')
                if text=='CLOUD_TRANSPORT_SAVED':saved+=1
                if text.startswith('CLOUD_TRANSPORT_ERROR'):errors+=1
            if len(buffer)>65536:raise RuntimeError('Serial line overflow')
        def configure(transport,allow_stop=True):
            nonlocal selected
            payload=dict(transport=transport,network='wifi')
            if transport=='mqtt':payload.update(host=a.host,port=8883,password=password)
            previous_saved=saved;previous_errors=errors;selected=None
            record('cloud transport '+transport+' (credentials omitted)','test')
            connection.write(('cloud transport '+json.dumps(payload,separators=(',',':'))+'\n').encode());connection.flush()
            deadline=time.monotonic()+80
            while saved==previous_saved:
                if errors!=previous_errors:raise RuntimeError('Device rejected transport configuration; secret omitted')
                if time.monotonic()>deadline:raise RuntimeError('No transport save confirmation')
                pump(allow_stop)
            connection.write(b'cloud status\n');deadline=time.monotonic()+30
            while selected!=transport.upper():
                if time.monotonic()>deadline:raise RuntimeError('Selected transport not verified')
                pump(allow_stop)
            record('Selected transport verified: '+selected,'test')
        def measure(phase,seconds):
            state['state']='MEASURING';state['phase']=phase;state['phaseStartedAt']=timestamp();state['phaseElapsedSeconds']=0
            record('Phase started '+phase,'test')
            deadline=time.monotonic()+seconds;started=time.monotonic()
            while time.monotonic()<deadline:
                state['phaseElapsedSeconds']=round(time.monotonic()-started,1);pump()
            state[phase.lower()+'FinishedAt']=timestamp()
        try:
            connection.open();record('Opened serial with DTR/RTS false; no MCU reset.','test')
            connection.write(b'cloud status\n');deadline=time.monotonic()+75
            while not identity or selected!='MQTT':
                if time.monotonic()>deadline:raise RuntimeError('Expected device and original MQTT configuration not verified')
                pump()
            state['phase']='SET_HTTP';changed=True;configure('http')
            measure('HTTP',a.http_seconds)
            state['phase']='RESTORE_MQTT';configure('mqtt');restored=True;state['restoredOriginal']=True
            measure('MQTT',a.mqtt_seconds)
            state['state']='COMPLETED'
        except Exception as e:
            state['state']='FAILED';state['error']=str(e);record(str(e),'test')
        finally:
            if changed and not restored and connection.is_open:
                state['phase']='RESTORE_MQTT_FINALLY'
                for attempt in range(1,4):
                    try:
                        configure('mqtt',allow_stop=False);restored=True;state['restoredOriginal']=True;break
                    except Exception as e:
                        state['restoreAttempt']=attempt;state['restoreError']=str(e)
                        record('Restore attempt failed: '+str(e),'test')
                if not restored:state['state']='RESTORE_FAILED'
            if connection.is_open:connection.close()
            state['finishedAt']=timestamp();write_status(a.output,state)
    print(json.dumps(state,indent=2))
    return 0 if state['state']=='COMPLETED' and restored else 1


if __name__=='__main__':raise SystemExit(main())
