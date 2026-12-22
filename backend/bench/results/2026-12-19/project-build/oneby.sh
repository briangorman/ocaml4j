#!/usr/bin/env bash
# compile the batch one unit per process, in order, into one directory; print each one's time
B=/dev/shm/ocamlj-cbuild; J=$1; D=$2; rm -rf $D; mkdir -p $D
read -ra args < $B/cmd.txt; args[0]=$J; args[2]=$D
opts=(); cmts=()
for a in "${args[@]}"; do case $a in *.cmt) cmts+=("$a"); c=${a%.cmt}.cmi; [ -f $c ] && cp $c $D/;; *) opts+=("$a");; esac; done
cd $B/javafx-calculator
for c in "${cmts[@]}"; do s=$(date +%s%N); "${opts[@]}" "$c" || exit 1; echo "$(( ($(date +%s%N)-s)/1000000 )) $(basename $c)"; done
