FROM python:3.12-slim
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY policy.py proxy.py metrics.py ./
EXPOSE 5432 9102
RUN mkdir /events && chown 65532:65532 /events
USER 65532:65532
CMD ["python", "-u", "proxy.py"]
