import jenkins.model.Jenkins
import hudson.security.HudsonPrivateSecurityRealm
import hudson.security.FullControlOnceLoggedInAuthorizationStrategy
import org.jenkinsci.plugins.workflow.job.WorkflowJob
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition

def server = Jenkins.get()
if (!new File(server.rootDir, 'exam-password').exists() && server.getItem('exchange') == null) {
    def realm = new HudsonPrivateSecurityRealm(false)
    def password = UUID.randomUUID().toString()
    realm.createAccount('admin', password)
    def file = new File(server.rootDir, 'exam-password')
    file.text = password + '\n'
    file.setReadable(false, false)
    file.setReadable(true, true)
    server.securityRealm = realm
    def policy = new FullControlOnceLoggedInAuthorizationStrategy()
    policy.allowAnonymousRead = false
    server.authorizationStrategy = policy
}
server.numExecutors = 1
server.save()
def job = server.getItem('exchange') ?: server.createProject(WorkflowJob, 'exchange')
job.definition = new CpsFlowDefinition(new File('/project/Jenkinsfile').getText('UTF-8'), true)
job.save()

if (!job.isBuilding() && !job.isInQueue()) {
    job.scheduleBuild2(10)
}