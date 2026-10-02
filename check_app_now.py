import paramiko
client = paramiko.SSHClient()
client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
client.connect('31.220.88.80', username='root', password='Upt2026', timeout=10)
stdin, stdout, stderr = client.exec_command('cat /opt/dbshield/frontend/src/App.tsx | grep "AdminPanel"')
print("AdminPanel lines:", stdout.read().decode())
client.close()
