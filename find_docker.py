import paramiko
client = paramiko.SSHClient()
client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
client.connect('31.220.88.80', username='root', password='Upt2026', timeout=10)
stdin, stdout, stderr = client.exec_command('docker inspect dbshield-backend-1 | grep "WorkingDir" -A 5 -B 5')
print("WorkingDir output:", stdout.read().decode())
stdin, stdout, stderr = client.exec_command('docker inspect dbshield-backend-1 | grep "Source"')
print("Mounts output:", stdout.read().decode())
client.close()
