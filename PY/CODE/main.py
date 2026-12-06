
"""
Karauli Shankar Mahadev — Central Command
==================================
Entry point. Run this file to launch the app:

    python main.py

See README.md for setup instructions (creating your .env file, etc).
"""

import sys

if __name__ == "__main__":
    if "--web" in sys.argv:
        from app.gui.web_server import run_web_server
        run_web_server()
    else:
        from app.gui.main_window import run
        run()
