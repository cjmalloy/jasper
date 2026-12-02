#!/bin/bash

case "${JASPER_GC}" in
	zgc)
		GC_OPTS="-XX:+UseZGC -XX:+UseStringDeduplication"
		;;
	parallel)
		GC_OPTS="-XX:+UseParallelGC"
		;;
	g1gc | *)
		GC_OPTS="-XX:+UseG1GC -XX:+UseStringDeduplication"
		;;
esac

if [ -z "$(ls -A /cr 2> /dev/null)" ]; then
	echo "Creating checkpoint..."
	java \
		-Djava.security.egd=file:/dev/./urandom \
		${JASPER_CORES:+-XX:ActiveProcessorCount=${JASPER_CORES}} \
		"-Xms${JASPER_HEAP:-512m}" \
		"-Xmx${JASPER_HEAP:-512m}" \
		-XX:+UseCompactObjectHeaders \
		${GC_OPTS} \
		-Dspring.context.checkpoint=onRefresh \
		-XX:CRaCCheckpointTo=/cr \
		-XX:CRaCMinPid=128 \
		org.springframework.boot.loader.launch.JarLauncher
fi

echo "Restoring the application..."
exec java \
	-Djava.security.egd=file:/dev/./urandom \
	"-Xms${JASPER_HEAP:-512m}" \
	"-Xmx${JASPER_HEAP:-512m}" \
	-XX:CRaCRestoreFrom=/cr \
	org.springframework.boot.loader.launch.JarLauncher
