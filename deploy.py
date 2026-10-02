import paramiko
import os

files_to_upload = {
    r"D:\BD II PROYECTO\backend\src\main\java\com\dbshield\infrastructure\adapter\in\web\controller\AuthController.java": 
        "/opt/dbshield/backend/src/main/java/com/dbshield/infrastructure/adapter/in/web/controller/AuthController.java",
    r"D:\BD II PROYECTO\frontend\src\pages\Login.tsx": 
        "/opt/dbshield/frontend/src/pages/Login.tsx",
    r"D:\BD II PROYECTO\frontend\src\pages\AdminUsers.tsx": 
        "/opt/dbshield/frontend/src/pages/AdminUsers.tsx"
}

client = paramiko.SSHClient()
client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
client.connect('31.220.88.80', username='root', password='Upt2026', timeout=10)

sftp = client.open_sftp()

for local_path, remote_path in files_to_upload.items():
    print(f"Uploading {local_path} to {remote_path}...")
    try:
        sftp.put(local_path, remote_path)
    except Exception as e:
        print(f"Failed to upload {local_path}: {e}")

sftp.close()

print("Rebuilding docker containers on VPS...")
stdin, stdout, stderr = client.exec_command('cd /opt/dbshield && docker compose up -d --build frontend backend')
for line in stdout:
    print(line, end="")
for line in stderr:
    print(line, end="")

client.close()
print("Done!")
