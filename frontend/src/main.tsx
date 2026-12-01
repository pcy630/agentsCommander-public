import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './app/App';
import './styles/layout.css';
import './styles/login.css';
import './styles/message.css';
import './styles/markdown.css';
import './styles/changes.css';
createRoot(document.getElementById('root')!).render(<StrictMode><App /></StrictMode>);
