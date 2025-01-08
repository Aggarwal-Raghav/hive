#!/usr/bin/env bash
# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements.  See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License.  You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
# ==============================================================================
# Hive Environment Configuration (dev-base)
# ==============================================================================

# --- Directory Paths ----------------------------------------------------------
export HADOOP_HOME="$HOME/Desktop/setup/hadoop"
export HIVE_HOME="$HOME/Desktop/setup/hive"
export HIVE_CONF_DIR="$HOME/Desktop/setup/hive/conf"
export HIVE_LOG_DIR="/tmp/hadoop/hive"

# --- Common JVM Options -------------------------------------------------------
COMMON_JVM_OPTS="-Djava.io.tmpdir=/tmp \
  -Dhive.log.dir=$HIVE_LOG_DIR \
  -Dhive.log.file=${SERVICE}.log \
  -XX:+HeapDumpOnOutOfMemoryError \
  -XX:HeapDumpPath=$HIVE_LOG_DIR/heapdump-${SERVICE}-%p-%t.hprof \
  -XX:+ExitOnOutOfMemoryError \
  -XX:+UseG1GC"

# --- Service-Specific Configurations ------------------------------------------
case "$SERVICE" in
  beeline)
    export HADOOP_HEAPSIZE=128
    export HADOOP_CLIENT_OPTS="$HADOOP_CLIENT_OPTS $COMMON_JVM_OPTS"
    ;;
  metastore)
    export HADOOP_HEAPSIZE=2048
    export HADOOP_CLIENT_OPTS="$HADOOP_CLIENT_OPTS $COMMON_JVM_OPTS"
    ;;
  hiveserver2)
    export HADOOP_HEAPSIZE=2048
    export HADOOP_CLIENT_OPTS="$HADOOP_CLIENT_OPTS $COMMON_JVM_OPTS"
    ;;
esac
