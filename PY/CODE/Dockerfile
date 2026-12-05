FROM python:3.12-slim

WORKDIR /app

COPY requirements-cloud.txt .
RUN pip install --no-cache-dir -r requirements-cloud.txt

COPY . .

ENV PYTHONUNBUFFERED=1
ENV PORT=8789

EXPOSE 8789

CMD ["python", "main.py", "--web"]
