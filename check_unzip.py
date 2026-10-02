import paramiko
client = paramiko.SSHClient()
client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
client.connect('31.220.88.80', username='root', password='Upt2026', timeout=10)
stdin, stdout, stderr = client.exec_command('cd /opt/dbshield && unzip -o update.zip')
print(stdout.read().decode()[:500])
print("Errors:", stderr.read().decode())
client.close()
