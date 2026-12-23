// Preloaded into every process the agent starts, to supply two things that Unix programs expect and Android lacks:
// interpreters at their usual paths, and hard links.
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

extern char **environ;
typedef int (*execve_fn)(const char *, char *const[], char *const[]);

static int real(const char *path, char *const argv[], char *const envp[]) {
  static execve_fn next;
  if (!next) next = (execve_fn)dlsym(RTLD_NEXT, "execve");
  return next(path, argv, envp);
}

// Maps a standard Unix location that is missing here to the same name in the app or in Android.
static const char *locate(const char *path, char out[PATH_MAX]) {
  static const char *const unix_dirs[] = {"/usr/bin/", "/usr/local/bin/", "/bin/", "/usr/sbin/", "/sbin/"};
  int known = 0;
  for (size_t i = 0; i < sizeof unix_dirs / sizeof *unix_dirs; i++) {
    size_t n = strlen(unix_dirs[i]);
    if (!strncmp(path, unix_dirs[i], n) && !strchr(path + n, '/')) known = 1;
  }
  if (!known || access(path, X_OK) == 0) return path;
  const char *name = strrchr(path, '/') + 1, *dirs[] = {getenv("APP_BIN"), "/system/bin"};
  for (int i = 0; i < 2; i++) {
    if (!dirs[i] || strlen(dirs[i]) + strlen(name) + 2 > PATH_MAX) continue;
    strcpy(out, dirs[i]);
    strcat(out, "/");
    strcat(out, name);
    if (access(out, X_OK) == 0) return out;
  }
  return path;
}

// Android has no /usr/bin, so a script that begins with "#!/usr/bin/env node" cannot start, which breaks most npm tools.
// This finds the interpreter by name instead.
int execve(const char *path, char *const argv[], char *const envp[]) {
  char program[PATH_MAX], interpreter[PATH_MAX], head[512];
  path = locate(path, program);
  int fd = access(path, X_OK) == 0 ? open(path, O_RDONLY | O_CLOEXEC) : -1;
  if (fd < 0) return real(path, argv, envp);
  ssize_t n = read(fd, head, sizeof head - 1);
  close(fd);
  if (n < 3 || head[0] != '#' || head[1] != '!') return real(path, argv, envp);
  head[n] = 0;
  char *end = strchr(head, '\n');
  if (!end) return real(path, argv, envp);
  while (end > head + 2 && strchr(" \t\r", end[-1])) end--;
  *end = 0;
  char *name = head + 2 + strspn(head + 2, " \t"), *option = name + strcspn(name, " \t");
  if (*option) *option++ = 0;
  option += strspn(option, " \t");
  const char *found = locate(name, interpreter);
  if (found == name) return real(path, argv, envp);

  size_t count = 0;
  while (argv[count]) count++;
  char *args[count + 4];
  size_t at = 0;
  args[at++] = (char *)found;
  if (*option) args[at++] = option;
  args[at++] = (char *)path;
  for (size_t i = 1; i < count; i++) args[at++] = argv[i];
  args[at] = NULL;
  return real(found, args, envp);
}

int execv(const char *path, char *const argv[]) { return execve(path, argv, environ); }

int execvpe(const char *name, char *const argv[], char *const envp[]) {
  if (strchr(name, '/')) return execve(name, argv, envp);
  const char *path = getenv("PATH");
  int denied = 0;
  for (const char *at = path ? path : "/system/bin"; *name;) {
    size_t n = strcspn(at, ":");
    char full[PATH_MAX];
    if (n + strlen(name) + 2 <= PATH_MAX) {
      memcpy(full, at, n);
      if (n) full[n++] = '/';
      strcpy(full + n, name);
      execve(full, argv, envp);
      if (errno == EACCES) denied = 1;
      else if (errno != ENOENT && errno != ENOTDIR) return -1;
    }
    at += strcspn(at, ":");
    if (!*at++) break;
  }
  errno = denied ? EACCES : ENOENT;
  return -1;
}

int execvp(const char *name, char *const argv[]) { return execvpe(name, argv, environ); }

static int copy(const char *from, const char *to) {
  char buffer[1 << 16];
  struct stat info;
  int in = open(from, O_RDONLY | O_CLOEXEC | O_NOFOLLOW), out = -1, saved;
  if (in < 0 || fstat(in, &info)) goto failed;
  if (!S_ISREG(info.st_mode)) {
    errno = EPERM;
    goto failed;
  }
  out = open(to, O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC, 0600);
  if (out < 0) goto failed;
  for (ssize_t n; (n = read(in, buffer, sizeof buffer));) {
    if (n < 0) goto failed;
    for (ssize_t at = 0, wrote; at < n; at += wrote)
      if ((wrote = write(out, buffer + at, n - at)) < 0) goto failed;
  }
  struct timespec times[] = {info.st_atim, info.st_mtim};
  if (fchmod(out, info.st_mode & 07777) || futimens(out, times)) goto failed;
  close(in);
  return close(out);
failed:
  saved = errno;
  if (in >= 0) close(in);
  if (out >= 0) close(out), unlink(to);
  errno = saved;
  return -1;
}

// Android forbids hard links to apps. DSH uses them to publish a finished file under a name that must not exist yet,
// so give the new name a finished copy, and still fail when the name is taken. Only Node gets this: other programs,
// such as git, check that a link is real, and have their own way out when linking fails.
static int in_node;

__attribute__((constructor)) static void identify(void) {
  const char *name = getprogname();
  in_node = !strcmp(name, "node") || !strcmp(name, "libnode.so");
}

int link(const char *from, const char *to) {
  static int (*next)(const char *, const char *);
  static int count;
  if (!next) next = (int (*)(const char *, const char *))dlsym(RTLD_NEXT, "link");
  if (next(from, to) == 0) return 0;
  if (!in_node || (errno != EACCES && errno != EPERM)) return -1;
  char draft[PATH_MAX];
  if (snprintf(draft, sizeof draft, "%s.%d-%d", to, getpid(), __atomic_add_fetch(&count, 1, __ATOMIC_RELAXED)) >= PATH_MAX) {
    errno = ENAMETOOLONG;
    return -1;
  }
  if (copy(from, draft)) return -1;
  int claim = open(to, O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC, 0600);
  if (claim < 0 || rename(draft, to)) {
    int saved = errno;
    unlink(draft);
    if (claim >= 0) close(claim), unlink(to);
    errno = saved;
    return -1;
  }
  close(claim);
  return 0;
}
