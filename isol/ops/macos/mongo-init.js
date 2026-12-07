db.getSiblingDB("notificationDatabase").createUser({
  user: "isol_api",
  pwd: process.env.MONGO_API_PASSWORD,
  roles: [{ role: "readWrite", db: "notificationDatabase" }],
});
