import paramiko
import sys

def run_ssh(host, user, password, commands):
    client = paramiko.SSHClient()
    client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
    try:
        client.connect(host, username=user, password=password, timeout=10)
        for cmd in commands:
            print(f"Executing: {cmd}")
            stdin, stdout, stderr = client.exec_command(cmd)
            out = stdout.read().decode().strip()
            err = stderr.read().decode().strip()
            if out: print("STDOUT:", out)
            if err: print("STDERR:", err)
            print("-" * 40)
    except Exception as e:
        print(f"Error: {e}")
    finally:
        client.close()

commands = [
    "find / -name docker-compose.yml -path '*/DB-SHIELD/*' 2>/dev/null", # Find the project directory
    "cd /root/BD\ II\ PROYECTO || cd /opt/DB-SHIELD || cd /home/*/DB-SHIELD || true", # Just trying a few common paths
]

run_ssh("31.220.88.80", "root", "Upt2026", commands)
