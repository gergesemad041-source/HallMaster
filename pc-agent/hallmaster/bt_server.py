"""Classic Bluetooth RFCOMM server using Python's built-in socket.AF_BLUETOOTH.

- Uses socket.AF_BLUETOOTH + socket.BTPROTO_RFCOMM natively (no third-party pybluez dependency).
- Registers the fixed HallMaster Service UUID in Windows Bluetooth SDP via Winsock WSASetServiceW
  so Android's `createRfcommSocketToServiceRecord(UUID)` discovers and connects seamlessly.
- Speaks the EXACT same newline-delimited JSON command protocol as the LAN HTTP/WS server.
- Gracefully degrades if the host PC has no Bluetooth radio or Bluetooth is disabled.
"""

from __future__ import annotations

import asyncio
import ctypes
from ctypes import wintypes
import json
import logging
import socket
import sys
import threading
import uuid
from typing import Any, Awaitable, Callable, Dict, Optional

from .protocol import BLUETOOTH_SERVICE_NAME, BLUETOOTH_SERVICE_UUID

logger = logging.getLogger("hallmaster.bluetooth")

# Windows Bluetooth Winsock constants
AF_BTH = 32
BTHPROTO_RFCOMM = 3
NS_BTH = 16
RNRSERVICE_REGISTER = 0
RNRSERVICE_DELETE = 2


class _GUID(ctypes.Structure):
    _fields_ = [
        ("Data1", wintypes.DWORD),
        ("Data2", wintypes.WORD),
        ("Data3", wintypes.WORD),
        ("Data4", ctypes.c_ubyte * 8),
    ]

    @classmethod
    def from_uuid(cls, uuid_str: str) -> "_GUID":
        u = uuid.UUID(uuid_str)
        data4 = (ctypes.c_ubyte * 8)(*u.bytes[8:])
        return cls(u.time_low, u.time_mid, u.time_hi_version, data4)


class _SOCKADDR_BTH(ctypes.Structure):
    _pack_ = 1
    _fields_ = [
        ("addressFamily", wintypes.USHORT),
        ("btAddr", ctypes.c_uint64),
        ("serviceClassId", _GUID),
        ("port", wintypes.ULONG),
    ]


class _SOCKET_ADDRESS(ctypes.Structure):
    _fields_ = [
        ("lpSockaddr", ctypes.c_void_p),
        ("iSockaddrLength", ctypes.c_int),
    ]


class _CSADDR_INFO(ctypes.Structure):
    _fields_ = [
        ("LocalAddr", _SOCKET_ADDRESS),
        ("RemoteAddr", _SOCKET_ADDRESS),
        ("iSocketType", ctypes.c_int),
        ("iProtocol", ctypes.c_int),
    ]


class _WSAQUERYSETW(ctypes.Structure):
    _fields_ = [
        ("dwSize", wintypes.DWORD),
        ("lpszServiceInstanceName", wintypes.LPWSTR),
        ("lpServiceClassId", ctypes.POINTER(_GUID)),
        ("lpVersion", ctypes.c_void_p),
        ("lpszComment", wintypes.LPWSTR),
        ("dwNameSpace", wintypes.DWORD),
        ("lpNSProviderId", ctypes.c_void_p),
        ("lpszContext", wintypes.LPWSTR),
        ("dwNumberOfProtocols", wintypes.DWORD),
        ("lpafpProtocols", ctypes.c_void_p),
        ("lpszQueryString", wintypes.LPWSTR),
        ("dwNumberOfCsAddrs", wintypes.DWORD),
        ("lpcsaBuffer", ctypes.POINTER(_CSADDR_INFO)),
        ("dwOutputFlags", wintypes.DWORD),
        ("lpBlob", ctypes.c_void_p),
    ]


class _WindowsSdpRegistration:
    """Registers/unregisters an RFCOMM SDP record on Windows using WSASetServiceW."""

    def __init__(self, service_uuid: str, service_name: str, channel: int, bt_addr_int: int = 0) -> None:
        self._service_uuid = service_uuid
        self._service_name = service_name
        self._channel = channel
        self._bt_addr_int = bt_addr_int
        self._registered = False
        # Keep ctypes structs alive for the lifetime of the registration
        self._guid: Optional[_GUID] = None
        self._sockaddr: Optional[_SOCKADDR_BTH] = None
        self._csaddr: Optional[_CSADDR_INFO] = None
        self._qs: Optional[_WSAQUERYSETW] = None

    def register(self) -> bool:
        if sys.platform != "win32":
            return False
        try:
            ws2 = ctypes.windll.ws2_32
            ws2.WSASetServiceW.argtypes = [ctypes.POINTER(_WSAQUERYSETW), wintypes.DWORD, wintypes.DWORD]
            ws2.WSASetServiceW.restype = ctypes.c_int

            self._guid = _GUID.from_uuid(self._service_uuid)
            self._sockaddr = _SOCKADDR_BTH(
                addressFamily=AF_BTH,
                btAddr=self._bt_addr_int,
                serviceClassId=self._guid,
                port=self._channel,
            )
            sa = _SOCKET_ADDRESS(
                lpSockaddr=ctypes.addressof(self._sockaddr),
                iSockaddrLength=ctypes.sizeof(_SOCKADDR_BTH),
            )
            self._csaddr = _CSADDR_INFO(
                LocalAddr=sa,
                RemoteAddr=sa,
                iSocketType=socket.SOCK_STREAM,
                iProtocol=BTHPROTO_RFCOMM,
            )
            self._qs = _WSAQUERYSETW()
            self._qs.dwSize = ctypes.sizeof(_WSAQUERYSETW)
            self._qs.lpszServiceInstanceName = self._service_name
            self._qs.lpServiceClassId = ctypes.pointer(self._guid)
            self._qs.lpszComment = "HallMaster Universal Smart Hall PC Agent"
            self._qs.dwNameSpace = NS_BTH
            self._qs.dwNumberOfCsAddrs = 1
            self._qs.lpcsaBuffer = ctypes.pointer(self._csaddr)

            rc = ws2.WSASetServiceW(ctypes.byref(self._qs), RNRSERVICE_REGISTER, 0)
            if rc != 0:
                err = ws2.WSAGetLastError()
                logger.warning("WSASetServiceW(REGISTER) returned rc=%d, WSAError=%d", rc, err)
                return False
            self._registered = True
            logger.info(
                "Registered Bluetooth SDP service '%s' UUID=%s on RFCOMM channel %d",
                self._service_name,
                self._service_uuid,
                self._channel,
            )
            return True
        except Exception as exc:
            logger.warning("Failed to register Bluetooth SDP record: %s", exc)
            return False

    def unregister(self) -> None:
        if not self._registered or self._qs is None or sys.platform != "win32":
            return
        try:
            ws2 = ctypes.windll.ws2_32
            ws2.WSASetServiceW(ctypes.byref(self._qs), RNRSERVICE_DELETE, 0)
        except Exception:
            pass
        finally:
            self._registered = False


def _bt_addr_str_to_int(addr: str) -> int:
    try:
        cleaned = addr.replace(":", "").replace("-", "").strip()
        return int(cleaned, 16) if cleaned else 0
    except ValueError:
        return 0


class BluetoothRfcommServer:
    """Threaded Classic Bluetooth RFCOMM server bridging commands into the asyncio loop."""

    def __init__(
        self,
        *,
        handle_command: Callable[[Dict[str, Any], str], Awaitable[Dict[str, Any]]],
        loop: asyncio.AbstractEventLoop,
        service_uuid: str = BLUETOOTH_SERVICE_UUID,
        service_name: str = BLUETOOTH_SERVICE_NAME,
    ) -> None:
        self._handle_command = handle_command
        self._loop = loop
        self.service_uuid = service_uuid
        self.service_name = service_name

        self._stop_event = threading.Event()
        self._thread: Optional[threading.Thread] = None
        self._server_sock: Optional[socket.socket] = None
        self._sdp: Optional[_WindowsSdpRegistration] = None

        self.available: bool = False
        self.channel: Optional[int] = None
        self.local_address: Optional[str] = None
        self.last_error: Optional[str] = None

    def start(self) -> bool:
        if not hasattr(socket, "AF_BLUETOOTH") or not hasattr(socket, "BTPROTO_RFCOMM"):
            self.last_error = "Python build does not expose socket.AF_BLUETOOTH / BTPROTO_RFCOMM"
            logger.warning("Bluetooth RFCOMM unavailable: %s", self.last_error)
            return False

        try:
            srv = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM)
            bdaddr_any = getattr(socket, "BDADDR_ANY", "00:00:00:00:00:00")
            btport_any = getattr(socket, "BTPORT_ANY", 0)
            srv.bind((bdaddr_any, btport_any))
            srv.listen(4)
            srv.settimeout(1.0)
            sockname = srv.getsockname()
            self.local_address = str(sockname[0])
            self.channel = int(sockname[1])
            self._server_sock = srv

            self._sdp = _WindowsSdpRegistration(
                self.service_uuid,
                self.service_name,
                self.channel,
                _bt_addr_str_to_int(self.local_address),
            )
            self._sdp.register()

            self.available = True
            self.last_error = None
            self._stop_event.clear()
            self._thread = threading.Thread(
                target=self._accept_loop,
                name="HallMasterBluetoothRFCOMM",
                daemon=True,
            )
            self._thread.start()
            logger.info(
                "Bluetooth RFCOMM server listening on %s channel %d (UUID=%s)",
                self.local_address,
                self.channel,
                self.service_uuid,
            )
            return True
        except OSError as exc:
            self.available = False
            self.last_error = str(exc)
            logger.warning(
                "Bluetooth RFCOMM adapter unavailable (%s); continuing with LAN/Wi-Fi only.",
                exc,
            )
            if self._server_sock is not None:
                try:
                    self._server_sock.close()
                except Exception:
                    pass
                self._server_sock = None
            return False

    def stop(self) -> None:
        self._stop_event.set()
        if self._sdp is not None:
            self._sdp.unregister()
            self._sdp = None
        if self._server_sock is not None:
            try:
                self._server_sock.close()
            except Exception:
                pass
            self._server_sock = None
        if self._thread is not None and self._thread.is_alive():
            self._thread.join(timeout=2.0)
        self._thread = None
        self.available = False

    def status_info(self) -> Dict[str, Any]:
        return {
            "available": self.available,
            "uuid": self.service_uuid,
            "channel": self.channel,
            "address": self.local_address,
            "last_error": self.last_error,
        }

    def _accept_loop(self) -> None:
        assert self._server_sock is not None
        while not self._stop_event.is_set():
            try:
                client_sock, client_addr = self._server_sock.accept()
            except socket.timeout:
                continue
            except OSError:
                if not self._stop_event.is_set():
                    logger.debug("Bluetooth accept socket closed", exc_info=True)
                break

            worker = threading.Thread(
                target=self._handle_client,
                args=(client_sock, client_addr),
                name=f"HallMasterBTClient-{client_addr[0]}",
                daemon=True,
            )
            worker.start()

    def _handle_client(self, client_sock: socket.socket, client_addr: Any) -> None:
        peer = f"bt:{client_addr[0]}"
        logger.info("Bluetooth client connected: %s", peer)
        client_sock.settimeout(2.0)
        buffer = bytearray()
        try:
            while not self._stop_event.is_set():
                try:
                    chunk = client_sock.recv(4096)
                except socket.timeout:
                    continue
                if not chunk:
                    break
                buffer.extend(chunk)
                while b"\n" in buffer:
                    nl_idx = buffer.index(b"\n")
                    raw_line = bytes(buffer[:nl_idx]).strip()
                    del buffer[: nl_idx + 1]
                    if not raw_line:
                        continue
                    resp = self._dispatch_line(raw_line, peer)
                    client_sock.sendall((json.dumps(resp, ensure_ascii=False) + "\n").encode("utf-8"))
        except OSError:
            logger.debug("Bluetooth client %s disconnected", peer)
        finally:
            try:
                client_sock.close()
            except Exception:
                pass
            logger.info("Bluetooth client closed: %s", peer)

    def _dispatch_line(self, raw_line: bytes, peer: str) -> Dict[str, Any]:
        try:
            payload = json.loads(raw_line.decode("utf-8"))
            if not isinstance(payload, dict):
                raise ValueError("JSON object expected")
        except Exception:
            return {"ok": False, "error_code": "INVALID_JSON", "message": "Malformed JSON command over Bluetooth."}

        fut = asyncio.run_coroutine_threadsafe(self._handle_command(payload, peer), self._loop)
        try:
            return fut.result(timeout=10.0)
        except Exception as exc:
            logger.exception("Error handling Bluetooth command from %s", peer)
            return {"ok": False, "error_code": "INTERNAL_ERROR", "message": str(exc)}
