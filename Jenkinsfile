node {
    timeout(time: 60, unit: 'MINUTES') {
        // Docker daemon resolves bind mounts on the host, not in Jenkins.
        def root = sh(returnStdout: true, script: '''
            docker inspect -f '{{range .Mounts}}{{if eq .Destination "/project"}}{{.Source}}{{end}}{{end}}' "$HOSTNAME"
        ''').trim()
        if (!root) { error('Cannot locate /project mount') }
        withEnv(["PROJECT_DIR=${root}", "COMPOSE_PARALLEL_LIMIT=1"]) {
            stage('Compose') {
                sh 'cd /project && docker compose config --quiet'
            }
            stage('Maven and images') {
                sh 'cd /project && docker compose pull --ignore-buildable --policy missing && docker compose build'
            }
            stage('Deploy and wait') {
                try {
                    sh 'cd /project && docker compose up -d --no-build --pull never --wait --wait-timeout 360'
                } catch (err) {
                    sh 'cd /project && docker compose ps -a && docker compose logs --tail 30'
                    throw err
                }
            }
            stage('Status') {
                sh 'cd /project && docker compose ps'
            }
        }
    }
}
