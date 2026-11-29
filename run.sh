#!/bin/sh
# MCRescueBackend - run the Spring Boot REST API against Microsoft SQL Server 2025.
# Usage: ./run.sh   (from the MCRescueBackend directory)

export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"

GRADLE=$(ls -1 /Applications/Android\ Studio.app/Contents/gradle-*/bin/gradle 2>/dev/null | sort -V | tail -1)

if [ -z "$GRADLE" ]; then
  echo "Gradle not found. Install Gradle or open the project in Android Studio."
  exit 1
fi

exec "$GRADLE" bootRun --no-daemon
