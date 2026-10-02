import paramiko
client = paramiko.SSHClient()
client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
client.connect('31.220.88.80', username='root', password='Upt2026', timeout=10)
stdin, stdout, stderr = client.exec_command('docker inspect dbshield-backend-1 | grep "com.docker.compose.project.working_dir"')
print("Working dir:", stdout.read().decode())
client.close()
