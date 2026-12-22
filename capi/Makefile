# Builds the C API bridge library against the OCaml 5.5.2 headers,
# into NATIVE_DIR/<platform>/ (linux-x86_64, linux-aarch64, macos-aarch64; see core Platform.id()).
OCAML_HEADERS ?= $(shell ocamlc -where)
NATIVE_DIR ?= target/native

# Overridable for cross-builds (QEMU tests build the aarch64 bridge on an x86_64 host):
#   make UNAME_M=aarch64 CC=aarch64-linux-gnu-gcc
UNAME_S ?= $(shell uname -s)
UNAME_M ?= $(shell uname -m)
ifeq ($(UNAME_S),Darwin)
  PLATFORM = macos-$(subst arm64,aarch64,$(UNAME_M))
  LIB = libocaml4j_capi.dylib
  # Stub libraries are linked with -flat_namespace -undefined suppress by ocamlmklib on macOS,
  # so their caml_* references resolve against this library once it is loaded globally.
  LDFLAGS = -dynamiclib -Wl,-undefined,dynamic_lookup
else
  PLATFORM = linux-$(UNAME_M)
  LIB = libocaml4j_capi.so
  LDFLAGS = -shared -lpthread -lm
endif
OUT = $(NATIVE_DIR)/$(PLATFORM)
CFLAGS = -O2 -g -fPIC -Wall -Wno-unused-function -I$(OCAML_HEADERS)

all: $(OUT)/$(LIB)

$(OUT)/$(LIB): capi.c Makefile
	mkdir -p $(OUT)
	$(CC) $(CFLAGS) -o $@ capi.c $(LDFLAGS)

clean:
	rm -rf target

.PHONY: all clean
