#!/bin/bash
mkdir -p bin
javac -d bin src/model/*.java src/security/*.java src/pharmacy/*.java src/server/*.java
java -cp bin server.VaultServer
