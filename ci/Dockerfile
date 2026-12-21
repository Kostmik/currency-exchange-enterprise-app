FROM docker:28-cli AS cli
FROM jenkins/jenkins:lts-jdk21
COPY --from=cli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=cli /usr/local/libexec/docker/cli-plugins/ /usr/local/lib/docker/cli-plugins/
RUN jenkins-plugin-cli --plugins workflow-aggregator
COPY init.groovy /usr/share/jenkins/ref/init.groovy.d/exam.groovy.override
