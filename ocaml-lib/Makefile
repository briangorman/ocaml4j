# Builds the OCaml-side libraries into _build/.
OCAMLC ?= ocamlc
B = _build

all: $(B)/jvm.cma

$(B)/jvm.cma: jvm/jvm.mli jvm/jvm.ml
	mkdir -p $(B)
	cp jvm/jvm.mli jvm/jvm.ml $(B)/
	cd $(B) && $(OCAMLC) -g -c jvm.mli && $(OCAMLC) -g -c jvm.ml && $(OCAMLC) -a -o jvm.cma jvm.cmo

clean:
	rm -rf $(B)

.PHONY: all clean
