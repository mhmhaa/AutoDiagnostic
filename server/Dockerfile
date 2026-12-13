FROM python:3.14-slim
WORKDIR /srv
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY app.py schemas.py polza.py *_*.sql ./server/
COPY legal/registration-consent.json ./server/legal/
USER 10001
EXPOSE 8000
CMD ["sh", "-c", "python -m server.app && exec uvicorn server.app:create_app --factory --host 0.0.0.0 --port 8000"]
