/*
 * Droidspaces v7 - Termux:VA Hardware Video Bridge
 *
 * Manages the Termux:VA daemon lifecycle on Android and bridges its socket
 * directory into the container so libva clients can use the phone's video
 * encoders and decoders.
 *
 * Copyright (C) 2026 ravindu644 <droidcasts@protonmail.com>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

#define _GNU_SOURCE
#include "droidspaces.h"
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>

#include "internal.h"

/* daemon child */

struct termuxva_args {
  int uid;
};

/*
 * Set up the forked child, perform the SELinux dance, and exec Termux:VA.
 * ready_fd: O_CLOEXEC write-end; EOF on execv success, byte on failure.
 * This function never returns on success.
 */
static void termuxva_child_wrapper(int ready_fd, void *user_data) {
  struct termuxva_args *args = (struct termuxva_args *)user_data;

  ds_daemon_child_preamble();

  setenv("TMPDIR", TX11_PREFIX "/tmp", 1);
  setenv("HOME", TX11_HOME, 1);
  setenv("PREFIX", TX11_PREFIX, 1);

  mkdir_p(TX11_PREFIX "/tmp/termux-va", 0777);

  /* Stay in droidspacesd (permissive) -- no domain transition needed.
   * untrusted_app_27 blocks execv of Termux binaries under enforcing. */
  ds_selinux_enter_domain();

  if (ds_drop_privileges(args->uid) < 0) {
    perror("[Termux:VA] privilege drop failed");
    if (write(ready_fd, "\x01", 1) < 0) { /* ignore */
    }
    _exit(1);
  }

  fprintf(stdout, "[Termux:VA] uid=%d socket=%s\n", (int)getuid(),
          TX11_TERMUX_VA_SOCK);
  fflush(stdout);

  char *argv[] = {TX11_TERMUX_VA_BIN, NULL};
  execv(argv[0], argv);
  perror("[Termux:VA] execv");
  if (write(ready_fd, "\x01", 1) < 0) { /* ignore */
  }
  _exit(1);
}

/* spawn */

static pid_t spawn_termuxva(int uid) {
  struct termuxva_args args = {.uid = uid};
  return ds_spawn_daemon(termuxva_child_wrapper, &args, "termuxva.log",
                         "Termux:VA", "Termux:VA");
}

/* public API */

int ds_termuxva_daemon_start(struct ds_config *cfg) {
  if (!cfg || !cfg->termux_va || !is_android())
    return -1;

  if (access(TX11_TERMUX_VA_BIN, X_OK) != 0) {
    ds_warn("Termux:VA: binary not found at %s. Is Termux:VA installed?",
            TX11_TERMUX_VA_BIN);
    return -1;
  }

  /* Reuse the daemon Droidspaces started, or one started by hand from Termux
   * (termux-va-start) so a manual start never races a second instance. */
  pid_t existing = ds_daemon_read_pid("termuxva.vpid");
  if (existing > 0) {
    ds_log("Termux:VA: daemon already running (PID %d)", (int)existing);
    cfg->termux_va_pid = existing;
    return 1;
  }

  struct stat st;
  if (stat(TX11_TERMUX_VA_SOCK, &st) == 0 && S_ISSOCK(st.st_mode)) {
    ds_log("Termux:VA: daemon already serving %s", TX11_TERMUX_VA_SOCK);
    return 1;
  }

  if (getuid() != 0) {
    ds_error("Termux:VA: not running as root");
    return -1;
  }

  int uid = ds_resolve_termux_uid();
  if (uid < 0)
    return -1;

  mkdir_p(TX11_PREFIX "/tmp/termux-va", 0777);

  ds_log("[Termux:VA] launching daemon (uid=%d)", uid);
  pid_t child = spawn_termuxva(uid);
  if (child <= 0)
    return -1;

  cfg->termux_va_pid = child;
  ds_daemon_write_pid("termuxva.vpid", child, NULL);

  if (wait_for_socket_or_death(child, TX11_TERMUX_VA_SOCK, 3000, 100000) == 0) {
    chmod(TX11_TERMUX_VA_SOCK, 0666);
    return 0;
  }
  ds_warn("Termux:VA: socket did not appear in 3s");
  return -1;
}

void ds_termuxva_daemon_stop(struct ds_config *cfg) {
  if (!cfg)
    return;
  /* Only stop a daemon Droidspaces launched; a hand-started one is the
   * user's to manage and its socket must not be unlinked here. */
  if (ds_daemon_read_pid("termuxva.vpid") <= 0)
    return;
  ds_global_daemon_stop(check_termux_va_needs, cfg->termux_va_pid,
                        &cfg->termux_va_pid, "termuxva.vpid",
                        TX11_TERMUX_VA_SOCK, "[Termux:VA]");
}

int ds_setup_termuxva_socket(struct ds_config *cfg) {
  if (!is_android() || !cfg->termux_va)
    return 0;
  return ds_bridge_termux_dir("termux-va", DS_TERMUX_VA_DIR, "Termux:VA");
}
