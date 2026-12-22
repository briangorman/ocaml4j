#!/usr/bin/env bash
# replay.sh COMPILER OUTDIR [extra env]: rerun the build's ocamljc command with another compiler and output dir
R=$(cd "$(dirname "$0")/../../../../.." && pwd); B=/dev/shm/ocamlj-cbuild; J=$1; D=$2
rm -rf $D; mkdir -p $D
read -ra args < $B/cmd.txt
args[0]=$J; args[2]=$D
for a in "${args[@]}"; do case $a in *.cmt) c=${a%.cmt}.cmi; [ -f $c ] && cp $c $D/;; esac; done
cd /dev/shm/ocamlj-cbuild/javafx-calculator && $R/scripts/capped.sh -m 8G -t 600 "${args[@]}"
