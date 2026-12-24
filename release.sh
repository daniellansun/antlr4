#!/usr/bin/env sh

TZ=UTC LC_ALL=C.UTF-8 mvn clean deploy -Dmaven.test.skip=true -Dfile.encoding=UTF-8 -Duser.language=en -Duser.timezone=UTC -Dmaven.build.cache.enabled=false
