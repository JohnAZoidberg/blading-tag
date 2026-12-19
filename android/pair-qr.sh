#!/bin/sh
# Wireless-debugging pairing by QR code, like Android Studio does it.
#
# The QR code carries a service name and password we make up. Scanning it
# (Developer options > Wireless debugging > "Pair device with QR code")
# makes the phone advertise an _adb-tls-pairing mDNS service under that
# name; we wait for it to show up and pair with the password.
#
# Usage: pair-qr.sh [adb]
set -eu

ADB=${1:-adb}

command -v qrencode >/dev/null 2>&1 || {
	echo "qrencode not found - install it (dnf/apt install qrencode)," >&2
	echo "or pair with a code instead: make pair CODE=123456" >&2
	exit 1
}

rand() { od -An -N"$1" -tx1 /dev/urandom | tr -d ' \n'; }
name="bladingtag-$(rand 4)"
pass=$(rand 6)

qrencode -t ANSIUTF8 "WIFI:T:ADB;S:$name;P:$pass;;"
echo "Scan with: Developer options > Wireless debugging > Pair device with QR code"
echo "(no camera handy? use 'Pair device with pairing code' and: make pair CODE=...)"

# Keep the adb server (and its mDNS discovery) up before polling.
"$ADB" start-server >/dev/null 2>&1 || true

i=0
while [ $i -lt 120 ]; do
	addr=$("$ADB" mdns services 2>/dev/null |
		awk -v n="$name" '$1 == n && /_adb-tls-pairing/ {print $NF; exit}')
	if [ -n "$addr" ]; then
		echo "pairing with $addr ..."
		"$ADB" pair "$addr" "$pass"
		echo "paired - 'make connect' attaches to the phone from now on"
		exit 0
	fi
	sleep 1
	i=$((i + 1))
done
echo "timed out waiting for the phone to scan the code" >&2
exit 1
