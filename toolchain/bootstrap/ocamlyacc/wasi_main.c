/* ocamlyacc as a WASI command (ocaml4j). WASI starts in "/": the working
   directory is taken from PWD first, so relative paths resolve as natively.
   wasi-libc has no mkstemp: a minimal one for ocamlyacc's temporary files. */
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

int ocamlyacc_main(int argc, char **argv);

int mkstemp(char *template)
{
  static unsigned long counter;
  size_t n = strlen(template);
  char *x = template + n;
  while (x > template && x[-1] == 'X') x--;
  for (int attempt = 0; attempt < 1000; attempt++) {
    unsigned long v = (unsigned long)time(NULL) * 1000003u + (++counter) * 7919u + (unsigned long)attempt;
    for (char *p = x; p < template + n; p++) { *p = "abcdefghijklmnopqrstuvwxyz0123456789"[v % 36]; v /= 36; }
    int fd = open(template, O_RDWR | O_CREAT | O_EXCL, 0600);
    if (fd >= 0 || errno != EEXIST) return fd;
  }
  return -1;
}

int main(int argc, char **argv)
{
  const char *pwd = getenv("PWD");
  if (pwd != NULL) chdir(pwd);
  return ocamlyacc_main(argc, argv);
}
