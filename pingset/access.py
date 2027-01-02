"""What can be switched on for a person in Pingset, and which address needs what (gate.py reads the table).

Chats are shared by the people in them; everything else belongs to one person. Who may see or write to whom inside
a chat is decided in accounts_here.py (`Reach`), because an address alone doesn't tell.
"""

from .gate import ADMIN, ANY, OPEN
from .people import Feature

FEATURES = (
    Feature("chat", "Chats and calls", "Messages, files and calls with people who wrote to them first, or whom they may find. Off: they get nothing"),
    Feature("people", "Find people", "See everybody who has an account here and start a chat with anybody", needs="chat"),
    Feature("groups", "Groups", "Make groups and invite people they know into them", needs="chat"),
    Feature("agents", "Agent keys", "Make agents of their own and give programs a key to their own chats", needs="chat"),
    Feature("summaries", "Chat summaries", "Let the AI model this server is connected to sum up their chats", needs="chat"),
)
NEWCOMERS = ("chat",)
V = "/api/v1"
RULES = (
    ("GET", f"{V}/health", OPEN),
    ("GET", "/api/docs/**", OPEN),
    ("GET", "/api/openapi.json", OPEN),
    ("GET", f"{V}/auth/status", OPEN),
    ("GET", f"{V}/auth/state", OPEN),
    ("POST", f"{V}/auth/login", OPEN),
    ("POST", f"{V}/auth/register", OPEN),
    ("GET", f"{V}/auth/sso/*", OPEN),
    ("POST", f"{V}/auth/sso/*", OPEN),
    ("GET", f"{V}/media/*", OPEN),                         # a signed address; asks itself whether its person still may `chat`
    ("GET", f"{V}/stickers/items/*/asset", OPEN),          # the built-in stickers only, the same for everybody
    ("*", f"{V}/auth/**", ANY),
    ("*", f"{V}/users/**", ADMIN),                         # the installed apps mean /contacts: see Front in accounts_here.py
    ("PUT", f"{V}/signup", ADMIN),
    ("*", f"{V}/admin/**", ADMIN),
    ("*", f"{V}/keys/**", "agents"),
    ("GET", f"{V}/agents/**", "chat"),                     # the agents somebody lets them use
    ("POST", f"{V}/agents/*/action", "chat"),
    ("*", f"{V}/agents/**", "agents"),
    ("POST", f"{V}/chats/group", "groups"),
    ("POST", f"{V}/chats/*/members", "groups"),
    ("POST", f"{V}/chats/*/summarize", "summaries"),       # uses the owner's model server
    *(("*", f"{V}/{p}/**", "chat") for p in (
        "contacts", "chats", "messages", "media", "stickers", "calls", "search", "storage", "feed", "changes", "activity", "ws", "bot")),
)
TOOLS = dict.fromkeys((
    "list_chats", "read_messages", "search_messages", "send_message", "list_contacts", "list_calls", "get_storage_stats",
    "get_activity_log", "undo_agent_action", "changes"), "chat")
STREAMS = ()                 # only the websocket stays open, and the gate watches those by itself
