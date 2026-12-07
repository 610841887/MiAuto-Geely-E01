"""Drive the shared BTstack host with a simulated USB HCI controller and phone."""
import argparse
import os
import selectors
import struct
import subprocess
import time
import uuid

p=argparse.ArgumentParser()
p.add_argument("host", nargs="+")
args=p.parse_args()
SERVICE=uuid.UUID("2abcc850-9935-4f8a-ba84-123456789100")
CLIENT=uuid.UUID("2abcc850-9935-4f8a-ba84-123456789101")
SERVER=uuid.UUID("2abcc850-9935-4f8a-ba84-123456789102")
ADV=bytes.fromhex("0201060303fbfc06160100010203")
SCAN=bytes.fromhex("0716020045303100")
PEER=bytes.fromhex("a1b2c3d4e5f6")

class Controller:
    def __init__(self,command,manufacturer=0xffff,le=True,warmup=False):
        self.child=subprocess.Popen(command,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE,bufsize=0)
        self.buffer=bytearray()
        self.commands=[]
        self.command_payloads=[]
        self.scan_response=SCAN
        self.manufacturer=manufacturer
        self.le=le
        self.rand=1
        self.selector=selectors.DefaultSelector()
        self.selector.register(self.child.stdout,selectors.EVENT_READ)
        if warmup:
            self.send(0x15)
        else:
            self.carlink()

    def carlink(self):
        lengths = bytes([len(ADV), len(self.scan_response)])
        self.send(0x10, lengths + SERVICE.bytes + CLIENT.bytes + SERVER.bytes + ADV + self.scan_response)

    def send(self,kind,data=b""):
        self.child.stdin.write(bytes([kind])+struct.pack("<H",len(data))+data)

    def event(self,code,data):
        self.send(4,bytes([code,len(data)])+data)

    def command(self,packet):
        op=struct.unpack_from("<H",packet)[0]
        self.commands.append(op)
        params=packet[3:]
        self.command_payloads.append((op, params))
        response=b""
        if op==0x1001:
            response=struct.pack("<BH BHH",6,0x22bb,6,self.manufacturer,0x22bb)
        elif op==0x1002:
            commands = bytearray(64)
            commands[14] = 0x80  # Read Buffer Size, used by BR/EDR ACL.
            commands[20] = 0x10  # Read Encryption Key Size.
            response = commands
        elif op==0x1003:
            response=bytes(4)+bytes([0x40 if self.le else 0])+bytes(3)
        elif op==0x1005:
            response=struct.pack("<HBHH",1024,0,8,0)
        elif op==0x1009:
            response=bytes.fromhex("010000000002")
        elif op==0x0c14:
            response=b"MiAuto Test\0"+bytes(236)
        elif op==0x2002:
            response=struct.pack("<HB",1024,8)
        elif op in (0x2003,0x201c):
            response=bytes(8)
        elif op==0x2018:
            response=self.rand.to_bytes(8,"little")
            self.rand+=1
        elif op==0x2007:
            response=b"\x00"
        elif op in (0x2008,0x2009):
            expected=ADV if op==0x2008 else self.scan_response
            assert params[0]==len(expected) and params[1:1+params[0]]==expected
        elif op==0x0406:
            self.event(0x0f,bytes([0,1])+struct.pack("<H",op))
            self.event(0x05,b"\x00"+params[:2]+b"\x13")
            return
        self.event(0x0e,b"\x01"+struct.pack("<H",op)+b"\x00"+response)

    def packet(self,timeout=3):
        deadline=time.monotonic()+timeout
        while time.monotonic()<deadline:
            if len(self.buffer)>=3:
                size=struct.unpack_from("<H",self.buffer,1)[0]
                assert size<=2048, repr(self.buffer[:90])
                if len(self.buffer)>=size+3:
                    kind=self.buffer[0]
                    data=bytes(self.buffer[3:3+size])
                    del self.buffer[:3+size]
                    if kind==1:
                        self.command(data)
                        continue
                    if kind==2:
                        handle=struct.unpack_from("<H",data)[0]&0xfff
                        self.event(0x13,b"\x01"+struct.pack("<HH",handle,1))
                    return kind,data
            if self.selector.select(max(0,deadline-time.monotonic())):
                chunk=os.read(self.child.stdout.fileno(),4096)
                assert chunk, (self.child.poll(),self.child.stderr.read().decode(errors="replace"))
                self.buffer.extend(chunk)
        raise AssertionError(f"Timed out; HCI commands {[hex(op) for op in self.commands]}")

    def await_packet(self,kind,timeout=4):
        deadline=time.monotonic()+timeout
        while time.monotonic()<deadline:
            result=self.packet(deadline-time.monotonic())
            if result[0]==kind:
                return result[1]
        raise AssertionError(f"Packet {kind:#x} not received")

    def att(self,pdu):
        l2cap=struct.pack("<HH",len(pdu),4)+pdu
        self.send(2,struct.pack("<HH",0x2040,len(l2cap))+l2cap)

    def att_response(self):
        packet=self.await_packet(2)
        assert struct.unpack_from("<H",packet,6)[0]==4,packet.hex()
        return packet[8:]

    def expect_no_att_packet(self):
        try:
            self.await_packet(2,timeout=0.2)
        except AssertionError as timeout:
            if "Timed out" in str(timeout) or "not received" in str(timeout):
                return
            raise
        raise AssertionError("Unexpected ATT data before the phone requested it")

    def await_status(self,message):
        until=time.monotonic()+3
        while time.monotonic()<until:
            if self.await_packet(0x80,timeout=until-time.monotonic())==message:
                return
        raise AssertionError("No matching BLE status was reported")

    def drain(self):
        try:
            while True:
                self.packet(0.15)
        except AssertionError as timeout:
            if "Timed out" not in str(timeout):
                raise

    def connect(self):
        body=bytes([1,0])+struct.pack("<H",0x40)+bytes([1,0])+PEER[::-1]+struct.pack("<HHHB",24,0,200,0)
        self.event(0x3e,body)
        assert self.await_packet(0x82)==PEER
        self.att(b"\x02"+struct.pack("<H",512))
        assert self.att_response()==b"\x03"+struct.pack("<H",512)

    def close(self):
        self.send(0x14)
        self.child.stdin.close()
        self.child.wait(timeout=5)
        errors=self.child.stderr.read().decode(errors="replace")
        assert self.child.returncode==0,errors
        self.selector.close()

def test_ble_name():
    controller = Controller(args.host, warmup=True)
    try:
        assert controller.await_packet(0x85, timeout=10)[0] == 1
        controller.drain()
        assert (0x200a, b"\x01") not in controller.command_payloads
        controller.carlink()
        controller.await_packet(0x81)
        name = "MiAuto演示".encode("utf-8")
        controller.scan_response = bytes([len(name) + 3, 0x16, 0x02, 0x00]) + name
        controller.send(0x17, name)
        controller.send(0x18, controller.scan_response)
        controller.drain()
        commands = dict(controller.command_payloads)
        assert commands[0x2009].startswith(bytes([len(controller.scan_response)]) + controller.scan_response)
        controller.connect()
        controller.send(0x17, b"x" * 17)
        controller.att(b"\x08" + struct.pack("<HHH", 1, 0xffff, 0x2a00))
        response = controller.att_response()
        assert response[:2] == bytes([9, 2 + len(name)]) and response[4:] == name, response.hex()
        print("PASS USB warm-up is silent and the UTF-8 name updates the BLE scan response and GAP Device Name.")
    finally:
        controller.close()


def test_session(manufacturer):
    controller=Controller(args.host,manufacturer)
    try:
        assert controller.await_packet(0x81,timeout=10)==b""
        controller.connect()
        controller.att(b"\x08"+struct.pack("<HHH",1,0xffff,0x2803))
        data=controller.att_response()
        assert data[0]==9 and data[1]==7,data.hex()
        controller.att(b"\x10"+struct.pack("<HHH",1,0xffff,0x2800))
        first=controller.att_response()
        assert first[0]==0x11,first.hex()
        assert first[:2]==b"\x11\x06",first.hex()
        next_service=struct.unpack_from("<H",first,len(first)-4)[0]+1
        controller.att(b"\x10"+struct.pack("<HHH",next_service,0xffff,0x2800))
        group=controller.att_response()
        assert group[0]==0x11 and group[1]==20,group.hex()
        assert group[6:]==SERVICE.bytes[::-1],group.hex()
        service_start=struct.unpack_from("<H",group,2)[0]
        controller.att(b"\x08"+struct.pack("<HHH",service_start,0xffff,0x2803))
        characteristics=controller.att_response()
        assert characteristics[:2]==b"\x09\x15",characteristics.hex()
        char_records=[characteristics[i:i+21] for i in range(2,len(characteristics),21)]
        handles={uuid.UUID(bytes=r[5:][::-1]):struct.unpack_from("<H",r,3)[0] for r in char_records}
        write_handle=handles[CLIENT]
        read_handle=handles[SERVER]
        controller.send(0x11,b"answer before any phone request")
        controller.expect_no_att_packet()
        payload=b'{"id":"test-phone","name":"test","mac":"test","model":"test","band":1}'
        controller.att(b"\x12"+struct.pack("<H",write_handle)+payload)
        assert controller.await_packet(0x83)==PEER+payload
        assert controller.att_response()==b"\x13"
        # The SDK's original stack returns a confirmed reply to the phone's request.
        # This CarWith peer has not written the optional subscription descriptor yet.
        answer=b'{"connection":"direct-reply"}'
        controller.send(0x11,answer)
        assert controller.att_response()==b"\x1d"+struct.pack("<H",read_handle)+answer
        controller.att(b"\x1e")
        controller.await_status(b"Phone confirmed the CarWith reply.")
        controller.att(b"\x12"+struct.pack("<HH",read_handle+1,0))
        assert controller.att_response()==b"\x13"
        for offset,part in ((0,payload[:31]),(31,payload[31:])):
            controller.att(b"\x16"+struct.pack("<HH",write_handle,offset)+part)
            assert controller.att_response()==b"\x17"+struct.pack("<HH",write_handle,offset)+part
        controller.att(b"\x18\x01")
        assert controller.await_packet(0x83)==PEER+payload
        assert controller.att_response()==b"\x19"
        controller.att(b"\x16"+struct.pack("<HH",write_handle,1020)+b"overflow")
        assert controller.att_response()[0]==0x17
        controller.att(b"\x18\x01")
        assert controller.att_response()[-1]==0x0d
        controller.att(b"\x16"+struct.pack("<HH",write_handle,3)+b"gap")
        assert controller.att_response()[0]==0x17
        controller.att(b"\x18\x01")
        assert controller.att_response()[-1]==0x07
        controller.att(b"\x18\x00")
        assert controller.att_response()==b"\x19"
        answer=b'{"connection":"test-data"}'
        controller.send(0x11,answer)
        controller.att(b"\x12"+struct.pack("<HH",read_handle+1,1))
        replies={controller.att_response(),controller.att_response()}
        assert replies=={b"\x13",b"\x1b"+struct.pack("<H",read_handle)+answer},replies
        answer=b'{"connection":"updated-data"}'
        controller.send(0x11,answer)
        assert controller.att_response()==b"\x1b"+struct.pack("<H",read_handle)+answer
        controller.att(b"\x0a"+struct.pack("<H",read_handle))
        assert controller.att_response()==b"\x0b"+answer
        controller.send(0x13)
        assert controller.await_packet(0x84)==PEER
        controller.connect()
        controller.att(b"\x0a"+struct.pack("<H",read_handle))
        assert controller.att_response()==b"\x0b", "previous phone connection information was retained"
        assert 0xfc00 not in controller.commands
        print(f"PASS HCI {manufacturer:04x}: advertising, GATT discovery, writes, direct confirmed reply, subscribe, read, and reconnect.")
    finally:
        controller.close()


test_ble_name()
test_session(0xffff)
test_session(10)
unsupported=Controller(args.host,le=False)
try:
    unsupported.await_status(b"This USB controller does not support Bluetooth LE.")
    unsupported.await_packet(0x87)
    assert 0x200a not in unsupported.commands
    print("PASS a controller without BLE does not advertise.")
finally:
    unsupported.close()
