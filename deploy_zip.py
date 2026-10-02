import paramiko
import os

client = paramiko.SSHClient()
client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
client.connect('31.220.88.80', username='root', password='Upt2026', timeout=10)

print("Uploading update.zip to VPS...")
sftp = client.open_sftp()
sftp.put(r"D:\BD II PROYECTO\update.zip", "/opt/dbshield/update.zip")
sftp.close()

print("Extracting update and rebuilding docker...")
command = """
cd /opt/dbshield
apt-get install unzip -y
unzip -o update.zip
rm update.zip
nohup docker compose up -d --build frontend backend > build.log 2>&1 &
"""
stdin, stdout, stderr = client.exec_command(command)
print("Update process started in background!")
client.close()
