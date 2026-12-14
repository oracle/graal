/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
 * Licensed under the Universal Permissive License v 1.0 as shown at https://oss.oracle.com/licenses/upl.
 */

function main() {
  i = 0;
  while (i < 3) {
    i = i + 1;
    continue;
  }
  return i;
}
