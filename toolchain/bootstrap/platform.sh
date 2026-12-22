#!/bin/sh
# Prints this host's platform name as the bootstrap's configurations are named (and as core's
# Platform.id(): linux-x86_64, linux-aarch64, macos-aarch64).
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64|Linux-amd64) echo linux-x86_64 ;;
  Linux-aarch64|Linux-arm64) echo linux-aarch64 ;;
  Darwin-arm64|Darwin-aarch64) echo macos-aarch64 ;;
  *) echo "$(uname -s | tr '[:upper:]' '[:lower:]')-$(uname -m)" ;;
esac
