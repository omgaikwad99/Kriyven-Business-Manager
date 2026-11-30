import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import App from './App';
import { startOfflineSync } from './offline/runtime';
import './styles.css';

startOfflineSync();

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
);
